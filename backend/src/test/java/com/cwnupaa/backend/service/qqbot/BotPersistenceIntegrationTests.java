package com.cwnupaa.backend.service.qqbot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.core.Parser;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Opt-in PostgreSQL audit. Supply only an isolated disposable local database:
 * -Dqqbot.audit=true -Dqqbot.audit.jdbcUrl=jdbc:postgresql://127.0.0.1:PORT/DB
 * -Dqqbot.audit.username=USER -Dqqbot.audit.password=PASSWORD.
 * Each test creates and removes its own random schema. No application configuration,
 * Spring Boot application, bot connection, external service, or scheduler is loaded.
 */
@EnabledIfSystemProperty(named = "qqbot.audit", matches = "true")
class BotPersistenceIntegrationTests {
    private static final LocalDateTime NOW = LocalDateTime.of(2031, 10, 26, 12, 0);
    private static final String GROUP = "A0B1C2D3E4F506789ABCDEF012345678";
    private static final String OTHER_GROUP = "9ABCDEF012345678A0B1C2D3E4F50678";
    private static final String APP_ID = "102400001";
    private static final String APP_SECRET = "isolated-official-app-secret";
    private static final String HYDRO_KEY = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
    private DriverManagerDataSource administrator;
    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private ObjectMapper json;
    private AnnotationConfigApplicationContext context;
    private BotConfigService configs;
    private BotTaskService tasks;
    private BotDeliveryStore deliveries;
    private String schema;
    private Path schemaFile;

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    @BeforeEach
    void setUpDisposableSchema() throws Exception {
        String url = required("qqbot.audit.jdbcUrl");
        // Refuse non-local targets even when the opt-in property was accidentally inherited.
        assertThat(url).as("Use the disposable PostgreSQL container on a loopback TCP port")
                .matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|localhost|\\[::1\\]):[1-9][0-9]{0,4}/[A-Za-z_][A-Za-z0-9_]*(?:\\?.*)?");
        String username = required("qqbot.audit.username");
        String password = System.getProperty("qqbot.audit.password", "");
        administrator = new DriverManagerDataSource(url, username, password);
        schema = "qqbot_audit_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(administrator).execute("CREATE SCHEMA " + schema);
        dataSource = new DriverManagerDataSource(url, username, password) {
            @Override public Connection getConnection() throws SQLException {
                Connection connection = super.getConnection();
                connection.setSchema(schema);
                return connection;
            }
            @Override public Connection getConnection(String user, String pass) throws SQLException {
                Connection connection = super.getConnection(user, pass);
                connection.setSchema(schema);
                return connection;
            }
        };
        jdbc = new JdbcTemplate(dataSource);
        schemaFile = Path.of("../SQL/schema.sql");
        if (!Files.isRegularFile(schemaFile)) schemaFile = Path.of("SQL/schema.sql");
        assertThat(schemaFile).isRegularFile();
        initializeSchema();
        json = new ObjectMapper().registerModule(new JavaTimeModule());
        startServices();
    }

    @AfterEach
    void removeDisposableSchema() {
        if (context != null) context.close();
        if (administrator != null && schema != null) new JdbcTemplate(administrator).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    private static String required(String property) {
        String value = System.getProperty(property);
        assertThat(value).as("Explicit isolated audit setting: " + property).isNotBlank();
        return value;
    }

    private void startServices() {
        context = new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(JdbcTemplate.class, () -> jdbc);
        context.registerBean(ObjectMapper.class, () -> json);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.register(Transactions.class, BotConfigService.class, BotTaskService.class, BotDeliveryStore.class, BotGovernanceStore.class);
        context.refresh();
        configs = context.getBean(BotConfigService.class);
        tasks = context.getBean(BotTaskService.class);
        deliveries = context.getBean(BotDeliveryStore.class);
    }

    private void restartServices() {
        context.close();
        startServices();
    }

    private void initializeSchema() throws Exception {
        String sql = Files.readString(schemaFile).replace("public.", schema + ".")
                .replace("SET search_path = public;", "SET search_path = " + schema + ";");
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            // Dollar-quoted function bodies stay intact. Concurrent indexes require their own statement.
            for (var query : Parser.parseJdbcSql(sql, true, false, true, false, false)) {
                statement.execute(query.nativeSql);
            }
        }
    }

    private BotTask task(String recurrence, LocalDateTime dueAt) {
        BotTask task = new BotTask();
        task.setTitle("隔离测试定时消息");
        task.setGroupId(GROUP);
        task.setContent("消息文本及图片");
        task.setImages(new ArrayList<>(List.of("https://www.example.com/logo.png")));
        task.setDueAt(dueAt);
        task.setRecurrence(recurrence);
        if ("INTERVAL".equals(recurrence)) task.setIntervalMinutes(15);
        return task;
    }

    private void enqueue(String key, BotTask task) {
        deliveries.enqueue(key, task.getGroupId(), task.getId(), null,
                new BotDeliveryStore.Payload(task.getContent(), task.getImages(), task.getDueAt(), task.getRevision()));
        // The test clock is explicit; do not depend on the container session time zone.
        jdbc.update("UPDATE qq_bot_delivery SET available_at=? WHERE delivery_key=?", NOW.minusDays(1), BotDeliveryStore.hash(key + ":" + task.getGroupId()));
    }

    private String status(BotDeliveryStore.Delivery delivery) {
        return jdbc.queryForObject("SELECT status FROM qq_bot_delivery WHERE delivery_key=?", String.class, delivery.key());
    }

    private LocalDateTime availableAt(BotDeliveryStore.Delivery delivery) {
        return jdbc.queryForObject("SELECT available_at FROM qq_bot_delivery WHERE delivery_key=?", LocalDateTime.class, delivery.key());
    }

    @Test
    void governancePersistsExactAllowedGroupsAndFinalizesEachEventOncePerApplication() {
        String otherApp = "102400002";
        String invite = "https://qm.qq.com/q/association";
        jdbc.update("INSERT INTO qq_bot_config(id,payload) VALUES(1,?)", json.createObjectNode().put("appId", APP_ID).toString());
        var store = context.getBean(BotGovernanceStore.class);
        var policy = new BotGovernanceStore.Policy(GROUP, true, " 校内同学 ", true,
                List.of(" 12345678 ", invite + "#share", invite, "12345678"));
        store.save(APP_ID, policy);
        var saved = store.getPolicy(APP_ID, GROUP);
        assertThat(saved).isEqualTo(new BotGovernanceStore.Policy(GROUP, true, "校内同学", true, List.of("12345678", invite)));
        assertThat(store.joinPolicies(APP_ID)).containsExactly(saved);
        assertThat(store.policies(otherApp)).isEmpty();
        assertThatThrownBy(() -> store.save(otherApp, policy)).isInstanceOf(IllegalArgumentException.class);

        for (var link : List.of(invite, invite + "2")) {
            var message = new QqBotConnection.GroupMessage(APP_ID, GROUP, "user", "message", "member",
                    "邀请", true, false, java.time.Instant.EPOCH, link);
            assertThat(BotModerationClassifier.adCandidate(message, saved.allowedGroups())).isEqualTo(!link.equals(invite));
        }
        assertThat(store.claim(APP_ID, GROUP, "user", "join", "event")).isTrue();
        assertThat(store.claim(APP_ID, GROUP, "user", "join", "event")).isFalse();
        assertThat(store.claim(otherApp, GROUP, "user", "join", "event")).isTrue();
        store.finish(APP_ID, GROUP, "join", "event", "approved", "first");
        store.finish(APP_ID, GROUP, "join", "event", "rejected", "replay");
        assertThat(store.recent(APP_ID)).singleElement().satisfies(row -> {
            assertThat(row.outcome()).isEqualTo("approved");
            assertThat(row.reason()).isEqualTo("first");
        });
        assertThat(store.recent(otherApp)).singleElement().extracting(BotGovernanceStore.Audit::outcome).isEqualTo("pending");

        assertThat(store.claimFragment(APP_ID,GROUP,"user","message")).isTrue();
        assertThat(store.claimFragment(APP_ID,GROUP,"user","message")).isFalse();
        store.finish(APP_ID,GROUP,"advert","message","kept","single");
        assertThat(store.claimFragment(APP_ID,GROUP,"user","message")).isTrue();
        store.finish(APP_ID,GROUP,"advert","message","recalled","combined");
        assertThat(store.claimFragment(APP_ID,GROUP,"user","message")).isFalse();
    }

    @Test
    void advertAuditPreservesTheEventIdentityAcrossRetriesAndLeavesLegacyRowsReadable() {
        var store = context.getBean(BotGovernanceStore.class);
        var original = new QqBotConnection.GroupMessage(APP_ID, GROUP, "sender", "msg", "member", "text", false,
                false, java.time.Instant.EPOCH, "", " QQ昵称\n ", " ");
        var replay = new QqBotConnection.GroupMessage(APP_ID, GROUP, "sender", "msg", "member", "text", false,
                false, java.time.Instant.EPOCH, "", "后来昵称", "群名片");
        assertThat(store.claimAdvert(original, "msg")).isTrue();
        assertThat(store.claimAdvert(replay, "msg")).isFalse();
        store.finish(APP_ID, GROUP, "advert", "msg", "manual", "待判定");
        assertThat(store.claimAdvertFragment(replay)).isTrue();
        store.finish(APP_ID, GROUP, "advert", "msg", "recalled", "组合消息");
        assertThat(store.claimAdvertFragment(original)).isFalse();
        assertThat(store.recent(APP_ID)).singleElement().satisfies(row -> {
            assertThat(row.username()).isEqualTo("QQ昵称");
            assertThat(row.memberNickname()).isEqualTo("群名片");
            assertThat(row.userId()).isEqualTo("sender");
        });
        assertThat(store.claim(APP_ID, GROUP, "other-sender", "advert", "legacy")).isTrue();
        assertThat(store.recent(APP_ID).getFirst()).satisfies(row -> {
            assertThat(row.username()).isNull();
            assertThat(row.memberNickname()).isNull();
        });
    }

    @Test
    void configurationSurvivesRestartRedactsSecretsAndPreservesBlankUpdates() {
        BotConfig config = new BotConfig();
        config.setEnabled(true);
        config.setAppId(APP_ID);
        config.setAppSecret(APP_SECRET);
        config.setHydroApiKey(HYDRO_KEY);
        config.setHydroBaseUrl("https://oj.example.com///");
        config.setPushGroups(new ArrayList<>(List.of(GROUP, GROUP, OTHER_GROUP)));
        config.setPushTraining(true);
        configs.save(config, 10L);

        BotConfig publicConfig = configs.publicConfig();
        assertThat(publicConfig.getAppSecret()).isNull();
        assertThat(publicConfig.getHydroApiKey()).isNull();
        assertThat(publicConfig.isAppSecretConfigured()).isTrue();
        assertThat(publicConfig.isHydroApiKeyConfigured()).isTrue();
        assertThat(publicConfig.getHydroBaseUrl()).isEqualTo("https://oj.example.com");
        assertThat(publicConfig.getPushGroups()).containsExactly(GROUP, OTHER_GROUP);
        assertThat(configs.get().getAppSecret()).isEqualTo(APP_SECRET);
        publicConfig.getPushGroups().clear();
        assertThat(configs.get().getPushGroups()).containsExactly(GROUP, OTHER_GROUP);

        BotConfig update = configs.publicConfig();
        update.setAppSecret("  ");
        update.setHydroApiKey(null);
        update.setTypingMillisPerChar(150);
        configs.save(update, 11L);
        restartServices();
        assertThat(configs.get().getAppSecret()).isEqualTo(APP_SECRET);
        assertThat(configs.get().getHydroApiKey()).isEqualTo(HYDRO_KEY);
        assertThat(configs.get().getTypingMillisPerChar()).isEqualTo(150);
        assertThat(jdbc.queryForObject("SELECT operator_id FROM qq_bot_config WHERE id=1", Long.class)).isEqualTo(11L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_config", Integer.class)).isEqualTo(1);

        BotConfig invalid = configs.publicConfig();
        invalid.setAppId("102400002");
        assertThatThrownBy(() -> configs.save(invalid, 12L)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("AppSecret");
        restartServices();
        assertThat(configs.get().getAppId()).isEqualTo(APP_ID);
        assertThat(configs.publicConfig().getAppSecret()).isNull();
    }

    @Test
    void legacyConfigKeepsGroupRestrictionsAndHydroSettingsWhileDisabled() throws Exception {
        var payload = json.createObjectNode();
        payload.put("enabled", true);
        payload.put("wsUrl", "ws://127.0.0.1:3001");
        payload.put("accessToken", "legacy-test-token");
        payload.put("hydroApiKey", HYDRO_KEY);
        payload.put("pushTraining", true);
        payload.putArray("queryGroups").add("123456789");
        payload.putArray("pushGroups").add("987654321");
        jdbc.update("INSERT INTO qq_bot_config(id,payload) VALUES(1,?)", json.writeValueAsString(payload));

        assertThat(configs.get().isEnabled()).isFalse();
        assertThat(configs.get().getHydroApiKey()).isEqualTo(HYDRO_KEY);
        BotConfig updated = configs.publicConfig();
        assertThat(updated.isAppSecretConfigured()).isFalse();
        assertThat(updated.isPushTraining()).isTrue();
        assertThat(updated.getQueryGroups()).containsExactly("123456789");
        assertThat(updated.getPushGroups()).containsExactly("987654321");
        updated.setAppId(APP_ID);
        updated.setAppSecret(APP_SECRET);
        updated.setEnabled(true);
        updated.setQueryGroups(List.of("123456789", "987654321"));
        assertThatThrownBy(() -> configs.save(updated, 12L)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("OpenID");
        updated.setQueryGroups(List.of("123456789"));
        configs.save(updated, 12L);
        assertThat(configs.get().isEnabled()).isTrue();
        assertThat(configs.get().getQueryGroups()).containsExactly("123456789");
        updated.setQueryGroups(List.of(GROUP));
        updated.setPushGroups(List.of(OTHER_GROUP));
        configs.save(updated, 12L);
        assertThat(configs.get().isEnabled()).isTrue();
        assertThat(configs.get().getHydroApiKey()).isEqualTo(HYDRO_KEY);
    }

    @Test
    void legacyTasksRemainEditableAndDoNotBlockOfficialTasks() throws Exception {
        BotTask legacy = task("DAILY", NOW.minusDays(1));
        legacy.setGroupId("123456789");
        for (int i = 0; i < 100; i++) {
            legacy.setId(UUID.randomUUID().toString());
            jdbc.update("INSERT INTO qq_bot_task (id,payload,due_at,enabled) VALUES (?,?,?,TRUE)",
                    legacy.getId(), json.writeValueAsString(legacy), legacy.getDueAt());
        }
        BotTask official = tasks.save(null, task("DAILY", NOW));

        assertThat(tasks.list()).hasSize(101);
        assertThat(tasks.due(NOW)).extracting(BotTask::getId).containsExactly(official.getId());
        BotTask storedLegacy = tasks.find(legacy.getId());
        assertThat(storedLegacy.getGroupId()).isEqualTo("123456789");
        storedLegacy.setGroupId(OTHER_GROUP);
        tasks.save(legacy.getId(), storedLegacy);
        assertThat(tasks.due(NOW)).extracting(BotTask::getId).containsExactly(legacy.getId(), official.getId());
    }

    @Test
    void taskEditRemovesPendingOldRevisionAndLateCompletionCannotOverwriteNewRevision() {
        BotTask original = tasks.save(null, task("DAILY", NOW.minusMinutes(5)));
        enqueue("original-sending", original);
        BotDeliveryStore.Delivery oldDelivery = deliveries.claim(NOW);
        assertThat(oldDelivery).isNotNull();
        enqueue("original-pending", original);

        BotTask edit = task("INTERVAL", NOW.plusDays(1));
        edit.setContent("新版内容");
        BotTask changed = tasks.save(original.getId(), edit);
        assertThat(changed.getId()).isEqualTo(original.getId());
        assertThat(changed.getRevision()).isNotEqualTo(original.getRevision());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_delivery WHERE status='pending'", Integer.class)).isZero();
        assertThat(status(oldDelivery)).isEqualTo("sending");

        deliveries.complete(oldDelivery, NOW.plusSeconds(1));
        BotTask afterLateCompletion = tasks.find(changed.getId());
        assertThat(afterLateCompletion.getRevision()).isEqualTo(changed.getRevision());
        assertThat(afterLateCompletion.getDueAt()).isEqualTo(NOW.plusDays(1));
        assertThat(afterLateCompletion.getContent()).isEqualTo("新版内容");
        assertThat(afterLateCompletion.getLastSentAt()).isNull();
        assertThat(afterLateCompletion.isEnabled()).isTrue();

        enqueue("new-revision", changed);
        restartServices();
        assertThat(tasks.find(changed.getId()).getRevision()).isEqualTo(changed.getRevision());
        assertThat(tasks.due(NOW)).isEmpty();
        assertThat(tasks.due(NOW.plusDays(1))).extracting(BotTask::getId).containsExactly(changed.getId());
        tasks.delete(changed.getId());
        assertThat(tasks.find(changed.getId())).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_delivery WHERE status='pending'", Integer.class)).isZero();
        assertThatThrownBy(() -> tasks.save(original.getId(), task("ONCE", NOW)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不存在");
    }

    @Test
    void outboxUniqueKeyIncludesGroupAndKeepsSentDeduplicationAfterRestart() {
        var payload = new BotDeliveryStore.Payload("第一版", List.of(), NOW, null);
        deliveries.enqueue("event-key", GROUP, null, "online", payload);
        deliveries.enqueue("event-key", GROUP, null, "online", new BotDeliveryStore.Payload("重复事件不得覆盖", List.of(), NOW, null));
        deliveries.enqueue("event-key", "987654321", null, "online", payload);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_delivery", Integer.class)).isEqualTo(2);
        var first = deliveries.claim(NOW);
        assertThat(first).isNotNull();
        assertThat(first.payload().text()).isEqualTo("第一版");
        deliveries.complete(first, NOW);
        var second = deliveries.claim(NOW);
        assertThat(second).isNotNull();
        assertThat(second.groupId()).isNotEqualTo(first.groupId());
        deliveries.complete(second, NOW);
        restartServices();
        deliveries.enqueue("event-key", GROUP, null, "online", payload);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_delivery", Integer.class)).isEqualTo(2);
        assertThat(deliveries.claim(NOW.plusMinutes(1))).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qq_bot_delivery WHERE status='sent'", Integer.class)).isEqualTo(2);
    }

    @Test
    void concurrentClaimsHaveOneWinnerAndAnExpiredLeaseIsRecoverable() throws Exception {
        deliveries.enqueue("parallel", GROUP, null, "board", new BotDeliveryStore.Payload("外榜", List.of(), NOW, null));
        int contenders = 8;
        CountDownLatch ready = new CountDownLatch(contenders), start = new CountDownLatch(1);
        var futures = new ArrayList<java.util.concurrent.Future<BotDeliveryStore.Delivery>>();
        try (var workers = Executors.newFixedThreadPool(contenders)) {
            for (int i = 0; i < contenders; i++) futures.add(workers.submit(() -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                return deliveries.claim(NOW);
            }));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var winners = new ArrayList<BotDeliveryStore.Delivery>();
            for (var future : futures) {
                var delivery = future.get(15, TimeUnit.SECONDS);
                if (delivery != null) winners.add(delivery);
            }
            assertThat(winners).hasSize(1);
            assertThat(status(winners.getFirst())).isEqualTo("sending");
            assertThat(jdbc.queryForObject("SELECT attempts FROM qq_bot_delivery", Integer.class)).isEqualTo(1);
        } finally { start.countDown(); }

        restartServices();
        assertThat(deliveries.claim(NOW.plusMinutes(2))).isNull();
        BotDeliveryStore.Delivery recovered = deliveries.claim(NOW.plusMinutes(3).plusSeconds(1));
        assertThat(recovered).isNotNull();
        assertThat(recovered.attempts()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT attempts FROM qq_bot_delivery", Integer.class)).isEqualTo(2);
    }

    @Test
    void staleLeaseCannotCompleteFailOrCancelANewerClaimOrAdvanceItsTask() {
        BotTask scheduled = tasks.save(null, task("DAILY", NOW));
        enqueue("lease-token", scheduled);
        BotDeliveryStore.Delivery oldLease = deliveries.claim(NOW);
        assertThat(oldLease).isNotNull();
        assertThat(oldLease.attempts()).isEqualTo(1);
        LocalDateTime reclaimedAt = NOW.plusMinutes(3).plusSeconds(1);
        BotDeliveryStore.Delivery currentLease = deliveries.claim(reclaimedAt);
        assertThat(currentLease).isNotNull();
        assertThat(currentLease.key()).isEqualTo(oldLease.key());
        assertThat(currentLease.attempts()).isEqualTo(2);

        deliveries.complete(oldLease, reclaimedAt.plusSeconds(1));
        assertThat(status(currentLease)).isEqualTo("sending");
        assertThat(tasks.find(scheduled.getId()).getLastSentAt()).isNull();
        assertThat(tasks.find(scheduled.getId()).getDueAt()).isEqualTo(NOW);

        deliveries.fail(oldLease, reclaimedAt.plusSeconds(2), "发送失败");
        assertThat(status(currentLease)).isEqualTo("sending");
        assertThat(tasks.find(scheduled.getId()).getLastError()).isNull();
        deliveries.cancel(oldLease);
        assertThat(status(currentLease)).isEqualTo("sending");
        assertThat(jdbc.queryForObject("SELECT lease_until FROM qq_bot_delivery WHERE delivery_key=?", LocalDateTime.class,
                currentLease.key())).isEqualTo(reclaimedAt.plusMinutes(3));
        assertThat(jdbc.queryForObject("SELECT attempts FROM qq_bot_delivery WHERE delivery_key=?", Integer.class,
                currentLease.key())).isEqualTo(2);

        deliveries.complete(currentLease, reclaimedAt.plusSeconds(3));
        assertThat(status(currentLease)).isEqualTo("sent");
        assertThat(tasks.find(scheduled.getId()).getLastSentAt()).isEqualTo(reclaimedAt.plusSeconds(3));
        assertThat(tasks.find(scheduled.getId()).getDueAt()).isEqualTo(NOW.plusDays(1));
    }

    @Test
    void failuresBackOffWithoutAdvancingOccurrenceAndSuccessfulRetryClearsError() {
        BotTask scheduled = tasks.save(null, task("INTERVAL", NOW));
        enqueue("retry", scheduled);
        LocalDateTime clock = NOW;
        int[] delays = {30, 60, 120, 240, 480, 960, 1920, 3600, 3600};
        for (int attempt = 0; attempt < delays.length; attempt++) {
            var delivery = deliveries.claim(clock);
            assertThat(delivery).as("claim attempt " + attempt).isNotNull();
            assertThat(delivery.attempts()).isEqualTo(attempt + 1);
            deliveries.fail(delivery, clock, "发送失败");
            assertThat(status(delivery)).isEqualTo("pending");
            LocalDateTime nextAttempt = clock.plusSeconds(delays[attempt]);
            assertThat(availableAt(delivery)).isEqualTo(nextAttempt);
            assertThat(deliveries.claim(nextAttempt.minusNanos(1000000))).isNull();
            BotTask pending = tasks.find(scheduled.getId());
            assertThat(pending.getDueAt()).isEqualTo(NOW);
            assertThat(pending.getLastSentAt()).isNull();
            assertThat(pending.getLastError()).contains("发送失败");
            assertThat(pending.isEnabled()).isTrue();
            clock = nextAttempt;
        }
        var successful = deliveries.claim(clock);
        assertThat(successful).isNotNull();
        deliveries.complete(successful, clock);
        BotTask finished = tasks.find(scheduled.getId());
        assertThat(finished.getLastError()).isNull();
        assertThat(finished.getLastSentAt()).isEqualTo(clock);
        assertThat(finished.getDueAt()).isAfter(clock);
        assertThat(status(successful)).isEqualTo("sent");
        assertThat(jdbc.queryForObject("SELECT last_error FROM qq_bot_delivery WHERE delivery_key=?", String.class, successful.key())).isNull();
    }

    @Test
    void partialDeliveryResumesWithSentPartsAfterRetryAndRestart() {
        BotTask scheduled = tasks.save(null, task("ONCE", NOW));
        enqueue("parts", scheduled);
        var delivery = deliveries.claim(NOW);
        assertThat(delivery).isNotNull();
        assertThat(delivery.payload().sentParts()).isZero();
        deliveries.recordProgress(delivery, 1, NOW);
        deliveries.fail(delivery, NOW, "发送失败");

        restartServices();
        var retry = deliveries.claim(NOW.plusSeconds(30));
        assertThat(retry).isNotNull();
        assertThat(retry.payload().sentParts()).isEqualTo(1);
        assertThat(retry.payload().text()).isEqualTo(scheduled.getContent());
        assertThat(retry.payload().images()).containsExactlyElementsOf(scheduled.getImages());
    }

    @Test
    void legacyTextCursorRebasesOnceAndKeepsNewProgressAcrossRestart() throws Exception {
        String confirmed = "已".repeat(1499) + "😀" + "发".repeat(1498);
        // Old splitting skips an entirely blank part. It also moves a split before a surrogate pair.
        String remaining = "文".repeat(500) + "📌";
        var stored = json.createObjectNode().put("text", " ".repeat(1500) + confirmed + remaining)
                .put("sentParts", 2).put("occurrence", NOW.toString());
        stored.putArray("images").add("https://www.example.com/logo.png");
        jdbc.update("INSERT INTO qq_bot_delivery(delivery_key,group_id,category,payload,available_at) VALUES(?,?,?,?,?)",
                "legacy-cursor", GROUP, "board", json.writeValueAsString(stored), NOW);

        var migrated = deliveries.claim(NOW);
        assertThat(migrated.payload().textStart()).isEqualTo(1500 + confirmed.length());
        assertThat(migrated.payload().plannedText()).isEqualTo(remaining);
        assertThat(migrated.payload().sentParts()).isZero();
        assertThat(deliveries.recordProgress(migrated, 1, NOW)).isTrue();
        deliveries.fail(migrated, NOW, "本地测试重试");

        restartServices();
        var retry = deliveries.claim(NOW.plusSeconds(30));
        assertThat(retry.payload().text()).isEqualTo(stored.path("text").asText());
        assertThat(retry.payload().plannedText()).isEqualTo(remaining);
        assertThat(retry.payload().sentParts()).isEqualTo(1);
        assertThat(QqMessageText.chunks(retry.payload().plannedText()).get(retry.payload().sentParts())).isEqualTo("📌");
        assertThat(retry.payload().images()).containsExactly("https://www.example.com/logo.png");
    }

    @Test
    void legacyCursorPastTheLastTextPartSkipsAlreadySentImages() throws Exception {
        var stored = json.createObjectNode().put("text", "文".repeat(1500)).put("sentParts", 2)
                .put("occurrence", NOW.toString());
        stored.putArray("images").add("https://www.example.com/first.png").add("https://www.example.com/second.png");
        jdbc.update("INSERT INTO qq_bot_delivery(delivery_key,group_id,category,payload,available_at) VALUES(?,?,?,?,?)",
                "legacy-image", GROUP, "board", json.writeValueAsString(stored), NOW);

        var migrated = deliveries.claim(NOW);
        assertThat(migrated.payload().textStart()).isEqualTo(1500);
        assertThat(migrated.payload().plannedText()).isEmpty();
        assertThat(migrated.payload().sentParts()).isEqualTo(1);
        assertThat(migrated.payload().images().get(migrated.payload().sentParts())).endsWith("second.png");
    }

    @Test
    void successfulCompletionDisablesOnceAndAdvancesAllRecurrencesPastMissedOccurrences() {
        for (String recurrence : List.of("ONCE", "DAILY", "WEEKLY", "INTERVAL")) {
            BotTask scheduled = tasks.save(null, task(recurrence, NOW));
            enqueue("complete-" + recurrence, scheduled);
            BotDeliveryStore.Delivery delivery = deliveries.claim(NOW);
            assertThat(delivery).isNotNull();
            LocalDateTime completedAt = switch (recurrence) {
                case "DAILY" -> NOW.plusDays(3).plusMinutes(17);
                case "WEEKLY" -> NOW.plusWeeks(3).plusMinutes(17);
                case "INTERVAL" -> NOW.plusMinutes(47);
                default -> NOW.plusMinutes(2);
            };
            deliveries.complete(delivery, completedAt);
            BotTask result = tasks.find(scheduled.getId());
            assertThat(result.getLastSentAt()).isEqualTo(completedAt);
            assertThat(result.getLastError()).isNull();
            assertThat(status(delivery)).isEqualTo("sent");
            if ("ONCE".equals(recurrence)) {
                assertThat(result.isEnabled()).isFalse();
                assertThat(result.getDueAt()).isEqualTo(NOW);
            } else {
                assertThat(result.isEnabled()).isTrue();
                assertThat(result.getDueAt()).isEqualTo(switch (recurrence) {
                    case "DAILY" -> NOW.plusDays(4);
                    case "WEEKLY" -> NOW.plusWeeks(4);
                    default -> NOW.plusHours(1);
                });
            }
            // A repeated completion of the old occurrence cannot advance a recurring task twice.
            deliveries.complete(delivery, completedAt.plusMinutes(1));
            BotTask repeated = tasks.find(scheduled.getId());
            assertThat(repeated.getDueAt()).isEqualTo(result.getDueAt());
            assertThat(repeated.getLastSentAt()).isEqualTo(result.getLastSentAt());
        }
    }

    @Test
    void serviceRestartPreservesExistingConfigTasksAndOutbox() throws Exception {
        BotConfig config = new BotConfig();
        config.setAppId(APP_ID);
        config.setAppSecret(APP_SECRET);
        config.setHydroApiKey(HYDRO_KEY);
        configs.save(config, 20L);
        BotTask scheduled = tasks.save(null, task("DAILY", NOW));
        enqueue("preserved", scheduled);
        String configBefore = jdbc.queryForObject("SELECT payload FROM qq_bot_config WHERE id=1", String.class);
        String taskBefore = jdbc.queryForObject("SELECT payload FROM qq_bot_task WHERE id=?", String.class, scheduled.getId());
        String outboxBefore = jdbc.queryForObject("SELECT payload FROM qq_bot_delivery", String.class);
        restartServices();
        assertThat(jdbc.queryForObject("SELECT payload FROM qq_bot_config WHERE id=1", String.class)).isEqualTo(configBefore);
        assertThat(jdbc.queryForObject("SELECT payload FROM qq_bot_task WHERE id=?", String.class, scheduled.getId())).isEqualTo(taskBefore);
        assertThat(jdbc.queryForObject("SELECT payload FROM qq_bot_delivery", String.class)).isEqualTo(outboxBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? AND table_name='oj_recent_contest' AND column_name='contests_endtime'", Integer.class, schema)).isEqualTo(1);
        restartServices();
        assertThat(configs.get().getHydroApiKey()).isEqualTo(HYDRO_KEY);
        assertThat(tasks.find(scheduled.getId()).getRevision()).isEqualTo(scheduled.getRevision());
        assertThat(deliveries.claim(NOW)).isNotNull();
    }
}
