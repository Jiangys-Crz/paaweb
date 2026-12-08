package com.cwnupaa.backend.service.qqbot;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@Service
public class BotGroupNameSync {
    private static final Logger log = LoggerFactory.getLogger(BotGroupNameSync.class);
    private final BotConfigService config;
    private final QqBotApi api;
    private final BotIdentityDirectory directory;
    private final JdbcTemplate jdbc;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon().name("qq-group-names").factory());
    public record Capability(String groupId, String role, String receiveMode, Instant checkedAt) {}
    private record Group(String appId, String groupId) {}
    private final Map<Group,Capability> capabilities = new ConcurrentHashMap<>();
    public List<Capability> capabilities(String appId) {
        return capabilities.entrySet().stream().filter(e -> e.getKey().appId().equals(appId)).map(Map.Entry::getValue)
                .sorted(Comparator.comparing(Capability::groupId)).toList();
    }

    private final Map<String,Instant> due = new LinkedHashMap<>();
    private String appId;
    private Instant refreshAt = Instant.MIN;
    private Instant pausedUntil = Instant.MIN;

    public BotGroupNameSync(BotConfigService config, QqBotApi api, BotIdentityDirectory directory, JdbcTemplate jdbc) {
        this.config=config; this.api=api; this.directory=directory; this.jdbc=jdbc;
    }
    @PostConstruct void start() { worker.scheduleWithFixedDelay(this::tick, 2, 3, TimeUnit.SECONDS); }
    @PreDestroy void close() { worker.shutdownNow(); }

    private void tick() {
        try {
            BotConfig current = config.get();
            if (!current.isEnabled() || !BotValidation.isAppId(current.getAppId())) return;
            Instant now = Instant.now();
            if (!Objects.equals(appId, current.getAppId())) {
                appId = current.getAppId();
                due.clear(); capabilities.clear(); refreshAt = Instant.MIN; pausedUntil = Instant.MIN;
            }
            if (!now.isBefore(refreshAt)) {
                var ids = new LinkedHashSet<>(current.getQueryGroups());
                ids.addAll(current.getPushGroups());
                ids.addAll(directory.recentGroupIds(appId));
                ids.addAll(jdbc.queryForList("""
                    SELECT DISTINCT payload::jsonb->>'groupId' FROM qq_bot_task
                    UNION SELECT group_id FROM qq_bot_group_policy WHERE app_id=?
                    """, String.class, appId));
                due.keySet().retainAll(ids);
                capabilities.keySet().removeIf(g -> !ids.contains(g.groupId()));
                for (String id : ids) if (BotValidation.isGroupOpenId(id)) due.putIfAbsent(id, Instant.MIN);
                refreshAt = now.plusSeconds(30);
            }
            refreshOneCapability(current, now);
            if (now.isBefore(pausedUntil)) return;
            for (var item : due.entrySet()) {
                if (now.isBefore(item.getValue())) continue;
                item.setValue(now.plus(Duration.ofMinutes(10)));
                String name = api.groupName(current, item.getKey());
                if (!name.isBlank()) directory.observeGroup(appId, item.getKey(), name);
                item.setValue(now.plus(Duration.ofHours(12)));
                break;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (QqBotApi.ApiException failure) {
            if (failure.code() == 11253 || failure.httpStatus() == 403) pausedUntil = Instant.now().plus(Duration.ofMinutes(30));
            else if (failure.httpStatus() == 429 || failure.code() == 100001) pausedUntil = Instant.now().plusSeconds(60);
        } catch (RuntimeException failure) {
            pausedUntil = Instant.now().plusSeconds(60);
            log.warn("QQ group name refresh deferred ({})", failure.getClass().getSimpleName());
        }
    }
    private void refreshOneCapability(BotConfig current, Instant now) throws InterruptedException {
        for (String id : due.keySet()) {
            Group key = new Group(appId, id);
            Capability saved = capabilities.get(key);
            if (saved != null && now.isBefore(saved.checkedAt().plus(Duration.ofMinutes(15)))) continue;
            String role = "unknown", mode = "unknown";
            try {
                var state = api.authenticated(current, "读取群管理能力", "/v2/groups/" + id + "/bot_state", null);
                role = state.path("member_role").asText("unknown");
                mode = state.path("recv_msg_setting").asText("unknown");
            } catch (QqBotApi.ApiException ignored) {
                // A bot without group-info permission can still receive message events.
            }
            capabilities.put(key, new Capability(id, role, mode, now));
            return;
        }
    }

}
