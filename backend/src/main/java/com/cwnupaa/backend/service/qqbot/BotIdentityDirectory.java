package com.cwnupaa.backend.service.qqbot;

import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class BotIdentityDirectory {
    public record Contact(String openId, String name, String alias, String memberNickname, String memberGroupId) {
        public Contact(String openId, String name, String alias) { this(openId, name, alias, null, null); }
    }
    public record MemberCard(String groupId, String userId, String memberNickname) {}
    public record Observation(String appId, String kind, String openId, String name, boolean active, String groupId, String memberNickname) {
        public Observation(String appId, String kind, String openId, String name, boolean active) {
            this(appId, kind, openId, name, active, null, null);
        }
    }
    private record Key(String appId, String kind, String openId, String groupId) {}
    private record Seen(Key key, String name, Instant nameAt, boolean active, Instant at) {}

    // Gateway receive and heartbeat processing must not wait for database I/O.
    private static final int MAX_PENDING = 4096;
    private static final String OBSERVE = """
        INSERT INTO qq_bot_identity AS i(app_id,kind,open_id,official_name,name_updated_at,active,last_seen_at)
        VALUES (?,?,?,?,?,?,?)
        ON CONFLICT (app_id,kind,open_id) DO UPDATE SET
            official_name = CASE WHEN i.name_updated_at IS NULL OR EXCLUDED.name_updated_at >= i.name_updated_at
                                 THEN COALESCE(EXCLUDED.official_name,i.official_name) ELSE i.official_name END,
            name_updated_at = GREATEST(i.name_updated_at,EXCLUDED.name_updated_at),
            active = CASE WHEN i.last_seen_at IS NULL OR EXCLUDED.last_seen_at >= i.last_seen_at
                          THEN EXCLUDED.active ELSE i.active END,
            last_seen_at = GREATEST(i.last_seen_at,EXCLUDED.last_seen_at)
        """;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final LinkedHashMap<Key, Seen> pending = new LinkedHashMap<>();

    public BotIdentityDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    void observed(Observation event) {
        if (!BotValidation.isAppId(event.appId()) || !BotValidation.isGroupOpenId(event.openId())) return;
        Key key = new Key(event.appId(), event.kind(), event.openId(), null);
        String name = cleanName(event.name());
        synchronized (pending) {
            Instant now = Instant.now();
            queue(key, name, event.active(), now);
            String card = cleanName(event.memberNickname());
            if (card != null && "user".equals(event.kind()) && BotValidation.isGroupOpenId(event.groupId()))
                queue(new Key(event.appId(), "user", event.openId(), event.groupId()), card, true, now);
        }
    }

    private void queue(Key key, String name, boolean active, Instant now) {
        Seen old = pending.remove(key);
        if (pending.size() >= MAX_PENDING) pending.pollFirstEntry();
        Instant nameAt = name == null ? null : now;
        if (name == null && old != null) {
            name = old.name();
            nameAt = old.nameAt();
        }
        pending.put(key, new Seen(key, name, nameAt, active, now));
    }

    @Scheduled(fixedDelay = 1000)
    @PreDestroy
    public synchronized void flush() {
        List<Seen> batch;
        synchronized (pending) { batch = List.copyOf(pending.values()); }
        if (batch.isEmpty()) return;
        var contacts = batch.stream().filter(row -> row.key().groupId() == null).toList();
        var cards = batch.stream().filter(row -> row.key().groupId() != null).toList();
        jdbc.batchUpdate(OBSERVE, contacts, 256, (ps, row) -> {
            ps.setString(1, row.key().appId());
            ps.setString(2, row.key().kind());
            ps.setString(3, row.key().openId());
            ps.setString(4, row.name());
            ps.setTimestamp(5, row.nameAt() == null ? null : Timestamp.from(row.nameAt()));
            ps.setBoolean(6, row.active());
            ps.setTimestamp(7, Timestamp.from(row.at()));
        });
        jdbc.batchUpdate("""
                INSERT INTO qq_bot_member_card AS c(app_id,group_id,user_id,member_nickname,seen_at) VALUES (?,?,?,?,?)
                ON CONFLICT (app_id,group_id,user_id) DO UPDATE SET member_nickname=EXCLUDED.member_nickname,seen_at=EXCLUDED.seen_at
                WHERE EXCLUDED.seen_at>=c.seen_at
                """, cards, 256, (ps, row) -> {
                    ps.setString(1, row.key().appId());
                    ps.setString(2, row.key().groupId());
                    ps.setString(3, row.key().openId());
                    ps.setString(4, row.name());
                    ps.setTimestamp(5, Timestamp.from(row.at()));
                });
        synchronized (pending) {
            // Keep any newer event that arrived while the transaction was writing.
            for (Seen row : batch) pending.remove(row.key(), row);
        }
    }

    public void observeGroup(String appId, String openId, String officialName) {
        String name = cleanName(officialName);
        if (!BotValidation.isAppId(appId) || !BotValidation.isGroupOpenId(openId) || name == null) return;
        jdbc.update("""
            INSERT INTO qq_bot_identity(app_id,kind,open_id,official_name,name_updated_at)
            VALUES (?,'group',?,?,CURRENT_TIMESTAMP)
            ON CONFLICT (app_id,kind,open_id) DO UPDATE SET
                official_name=EXCLUDED.official_name, name_updated_at=EXCLUDED.name_updated_at
            """, appId, openId, name);
    }

    public List<String> recentGroupIds(String appId) {
        return jdbc.queryForList("""
            SELECT open_id FROM qq_bot_identity WHERE app_id=? AND kind='group' AND active
            ORDER BY last_seen_at DESC NULLS LAST,open_id LIMIT 100
            """, String.class, appId);
    }

    public List<Contact> recentUsers(String appId) {
        return jdbc.query("""
            SELECT u.open_id,u.official_name,u.alias,c.member_nickname,c.group_id
            FROM (SELECT app_id,open_id,official_name,alias,last_seen_at FROM qq_bot_identity
                  WHERE app_id=? AND kind='user' AND active ORDER BY last_seen_at DESC NULLS LAST,open_id LIMIT 100) u
            LEFT JOIN LATERAL (SELECT group_id,member_nickname FROM qq_bot_member_card
                  WHERE app_id=u.app_id AND user_id=u.open_id ORDER BY seen_at DESC,group_id LIMIT 1) c ON TRUE
            ORDER BY u.last_seen_at DESC NULLS LAST,u.open_id
            """, (rs, n) -> new Contact(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5)), appId);
    }

    public List<MemberCard> memberCards(String appId, Collection<String> groupIds, Collection<String> userIds) {
        if (groupIds.isEmpty() || userIds.isEmpty()) return List.of();
        return named.query("""
            SELECT group_id,user_id,member_nickname FROM qq_bot_member_card
            WHERE app_id=:app AND group_id IN (:groups) AND user_id IN (:users)
            """, Map.of("app", appId, "groups", groupIds, "users", userIds),
                (rs, n) -> new MemberCard(rs.getString(1),rs.getString(2),rs.getString(3)));
    }

    public List<Contact> groups(String appId, Collection<String> ids) {
        return contacts(appId, "group", ids);
    }

    public List<Contact> users(String appId, Collection<String> ids) {
        return contacts(appId, "user", ids);
    }

    private List<Contact> contacts(String appId, String kind, Collection<String> ids) {
        if (ids.isEmpty()) return List.of();
        var entries = new LinkedHashMap<String, Contact>();
        for (String id : ids) if (BotValidation.isGroupOpenId(id)) entries.put(id, new Contact(id, null, null));
        if (entries.isEmpty()) return List.of();
        named.query("""
            SELECT open_id,official_name,alias FROM qq_bot_identity
            WHERE app_id=:app AND kind=:kind AND open_id IN (:ids)
            """, Map.of("app", appId, "kind", kind, "ids", new ArrayList<>(entries.keySet())), rs -> {
                String id = rs.getString(1);
                entries.put(id, new Contact(id, rs.getString(2), rs.getString(3)));
            });
        return List.copyOf(entries.values());
    }

    public void setAlias(String appId, String kind, String openId, String alias) {
        if (!BotValidation.isAppId(appId) || !List.of("group", "user").contains(kind) || !BotValidation.isGroupOpenId(openId))
            throw new IllegalArgumentException("无效的机器人或 OpenID");
        String trimmed = Objects.requireNonNullElse(alias, "").strip();
        if (trimmed.codePointCount(0, trimmed.length()) > 128 || trimmed.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("备注须为单行，最多128个字");
        if (trimmed.isEmpty()) {
            jdbc.update("UPDATE qq_bot_identity SET alias=NULL WHERE app_id=? AND kind=? AND open_id=?", appId, kind, openId);
        } else {
            jdbc.update("""
                INSERT INTO qq_bot_identity(app_id,kind,open_id,alias) VALUES(?,?,?,?)
                ON CONFLICT (app_id,kind,open_id) DO UPDATE SET alias=EXCLUDED.alias
                """, appId, kind, openId, trimmed);
        }
    }

    static String cleanName(String name) {
        if (name == null) return null;
        StringBuilder clean = new StringBuilder();
        name.codePoints().filter(c -> !Character.isISOControl(c)).limit(128).forEach(clean::appendCodePoint);
        String value = clean.toString().strip();
        return value.isEmpty() ? null : value;
    }
}
