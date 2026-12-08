package com.cwnupaa.backend.service.qqbot;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

@Service
public class BotGovernanceStore {
    public record Policy(String groupId, boolean joinEnabled, String joinPolicy, boolean recallEnabled, List<String> allowedGroups) {}
    public record Audit(long id, String groupId, String userId, String kind, String outcome, String reason,
                        Instant createdAt, String username, String memberNickname) {}

    private static final String POLICIES = "SELECT group_id, join_enabled, join_policy, recall_enabled, allowed_groups FROM qq_bot_group_policy WHERE app_id=?";
    private final JdbcTemplate jdbc;
    public BotGovernanceStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static Policy policy(ResultSet row, int index) throws SQLException {
        return new Policy(row.getString(1), row.getBoolean(2), row.getString(3), row.getBoolean(4), List.of((String[]) row.getArray(5).getArray()));
    }
    public List<Policy> policies(String appId) {
        return jdbc.query(POLICIES + " ORDER BY group_id", BotGovernanceStore::policy, appId);
    }
    public List<Policy> joinPolicies(String appId) {
        return jdbc.query(POLICIES + " AND join_enabled ORDER BY group_id", BotGovernanceStore::policy, appId);
    }
    public Policy getPolicy(String appId, String groupId) {
        var rows = jdbc.query(POLICIES + " AND group_id=?", BotGovernanceStore::policy, appId, groupId);
        return rows.isEmpty() ? new Policy(groupId, false, "", false, List.of()) : rows.getFirst();
    }
    @Transactional
    public void save(String appId, Policy policy) {
        if (!BotValidation.isAppId(appId)) throw new IllegalArgumentException("请选择已配置的机器人");
        BotValidation.group(policy.groupId());
        String rule = policy.joinPolicy() == null ? "" : policy.joinPolicy().strip();
        if (rule.length() > 2000 || (policy.joinEnabled() && rule.isEmpty())) throw new IllegalArgumentException("启用入群审批时请填写通过条件，最多 2000 字");
        List<String> allowed = validatedGroups(policy.allowedGroups());
        String current = jdbc.query("SELECT payload::jsonb->>'appId' FROM qq_bot_config WHERE id=1 FOR SHARE",
            rs -> rs.next() ? rs.getString(1) : "", new Object[0]);
        if (!appId.equals(current)) throw new IllegalArgumentException("机器人已切换，请刷新后再保存");
        jdbc.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO qq_bot_group_policy (app_id,group_id,join_enabled,join_policy,recall_enabled,allowed_groups)
                VALUES(?,?,?,?,?,?) ON CONFLICT(app_id,group_id) DO UPDATE SET join_enabled=EXCLUDED.join_enabled,
                join_policy=EXCLUDED.join_policy, recall_enabled=EXCLUDED.recall_enabled, allowed_groups=EXCLUDED.allowed_groups
                """);
            ps.setString(1,appId); ps.setString(2,policy.groupId()); ps.setBoolean(3,policy.joinEnabled());
            ps.setString(4,rule); ps.setBoolean(5,policy.recallEnabled());
            ps.setArray(6, con.createArrayOf("text", allowed.toArray(String[]::new)));
            return ps;
        });
    }
    static List<String> validatedGroups(List<String> values) {
        if (values == null) return List.of();
        if (values.size() > 100) throw new IllegalArgumentException("协会群号和邀请链接最多 100 条");
        Set<String> allowed = new LinkedHashSet<>();
        for (String value : values) {
            String item = value == null ? "" : value.strip();
            if (item.length() > 1024 || !(item.matches("[1-9][0-9]{4,11}") || isInvitation(item))) {
                throw new IllegalArgumentException("请填写 5–12 位 QQ 群号，或包含具体邀请信息的 QQ 官方群链接");
            }
            int fragment = item.indexOf('#');
            allowed.add(fragment < 0 ? item : item.substring(0, fragment));
        }
        return List.copyOf(allowed);
    }
    private static boolean isInvitation(String input) {
        try {
            URI uri = URI.create(input);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() != -1) return false;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if ("mqqapi".equalsIgnoreCase(uri.getScheme())) return "card".equals(host) && "/show_pslcard".equals(uri.getPath()) && uri.getRawQuery() != null;
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            return (Set.of("qun.qq.com","qm.qq.com","jq.qq.com").contains(host) && (uri.getPath().length() > 1 || uri.getRawQuery() != null))
                    || ("qq.cn".equals(host) && uri.getPath().startsWith("/qqgroup/") && uri.getPath().length() > "/qqgroup/".length());
        } catch (IllegalArgumentException ignored) { return false; }
    }

    public boolean claim(String appId, String groupId, String userId, String kind, String eventKey) {
        return claim(appId, groupId, userId, kind, eventKey, null, null);
    }
    public boolean claimAdvert(QqBotConnection.GroupMessage message, String eventKey) {
        return claim(message.appId(), message.groupId(), message.userId(), "advert", eventKey,
                BotIdentityDirectory.cleanName(message.username()), BotIdentityDirectory.cleanName(message.memberNickname()));
    }
    private boolean claim(String appId, String groupId, String userId, String kind, String eventKey, String username, String memberNickname) {
        return jdbc.update("""
            INSERT INTO qq_bot_moderation_log (app_id,group_id,user_id,kind,event_key,sender_username,member_nickname)
            VALUES(?,?,?,?,?,?,?)
            ON CONFLICT(app_id,group_id,kind,event_key) DO NOTHING
            """, appId,groupId,userId,kind,digest(eventKey),username,memberNickname) == 1;
    }
    /** New context may resolve an earlier keep/manual assessment. Never repeat an attempted withdrawal. */
    public boolean claimFragment(String appId, String groupId, String userId, String messageId) {
        return claimFragment(appId, groupId, userId, messageId, null, null);
    }
    public boolean claimAdvertFragment(QqBotConnection.GroupMessage message) {
        return claimFragment(message.appId(), message.groupId(), message.userId(), message.messageId(),
                BotIdentityDirectory.cleanName(message.username()), BotIdentityDirectory.cleanName(message.memberNickname()));
    }
    private boolean claimFragment(String appId, String groupId, String userId, String messageId, String username, String memberNickname) {
        return jdbc.update("""
            INSERT INTO qq_bot_moderation_log AS log (app_id,group_id,user_id,kind,event_key,sender_username,member_nickname)
            VALUES(?,?,?,'advert',?,?,?)
            ON CONFLICT(app_id,group_id,kind,event_key) DO UPDATE SET outcome='pending',reason='',
                sender_username=COALESCE(log.sender_username, EXCLUDED.sender_username),
                member_nickname=COALESCE(log.member_nickname, EXCLUDED.member_nickname)
            WHERE log.outcome IN ('kept','manual') AND log.user_id=EXCLUDED.user_id
            """,appId,groupId,userId,digest(messageId),username,memberNickname) == 1;
    }

    public void finish(String appId,String groupId,String kind,String eventKey,String outcome,String reason) {
        String note = reason == null ? "" : reason;
        jdbc.update("UPDATE qq_bot_moderation_log SET outcome=?,reason=left(?,300) WHERE app_id=? AND group_id=? AND kind=? AND event_key=? AND outcome='pending'",
                outcome,note,appId,groupId,kind,digest(eventKey));
    }
    public List<Audit> recent(String appId) {
        return jdbc.query("""
            SELECT id,group_id,user_id,kind,outcome,reason,created_at,sender_username,member_nickname
            FROM qq_bot_moderation_log WHERE app_id=? ORDER BY id DESC LIMIT 100
            """, (rs,n) -> new Audit(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getString(6),rs.getTimestamp(7).toInstant(),rs.getString(8),rs.getString(9)),appId);
    }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
