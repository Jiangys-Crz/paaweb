package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.service.*;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.config.SignupWriteAdmissionConfig;
import com.cwnupaa.backend.task.EventSignupNotificationTask;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.DefaultTransactionStatus;

import javax.sql.DataSource;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

/** Opt-in LOCAL audit. No real authentication, SMTP, production data, or remote hosts. */
@SpringJUnitConfig(SignupConcurrencyAuditTest.Config.class)
@MockBean({BoardReactionService.class, EmailService.class, AdmissionTicketPdfService.class, FileAccessPolicy.class,
        SecurityAuditService.class, CertificateGrantService.class, ResolverPhotoService.class, ResolverEngineService.class,
        ExternalBoardRosterService.class, ExternalBoardAwardGroupService.class})
@EnabledIfSystemProperty(named = "signup.audit", matches = "true")
class SignupConcurrencyAuditTest {
    @Autowired @Qualifier("controllerA") private EventController controller;
    @Autowired @Qualifier("controllerB") private EventController replica;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private HikariDataSource pool;
    @Autowired private AuditTransactions transactions;
    @Autowired private QueryCounter queryCounter;
    @Autowired private EmailService email;
    @Autowired private EventSignupNotificationService notifications;
    @Autowired private EventSignupNotificationTask notificationTask;
    @Autowired private SchoolSignupAdminController schoolController;
    @Autowired private ExternalBoardService boardService;
    @Autowired private com.cwnupaa.backend.mapper.UserMapper users;
    private final AtomicLong mailMs = new AtomicLong();
    private final List<Map<String,Object>> results = new ArrayList<>();

    @Test void collectPerformanceAndCorrectnessEvidence() throws Exception {
        assertThat(AopUtils.isAopProxy(controller)).isTrue();
        assertThat(AopUtils.isAopProxy(replica)).isTrue();
        assertThat(((org.springframework.aop.framework.Advised) controller).getAdvisors()).hasSizeGreaterThanOrEqualTo(2);
        createFixtures();
        useIndependentReplicaGuard();
        doAnswer(call -> {
            if (mailMs.get() > 0) Thread.sleep(mailMs.get());
            return null;
        }).when(email).sendEventSignupStatusToRecipient(anyString(), nullable(String.class), anyString(), nullable(String.class), anyString(), nullable(String.class));
        load("warmup", 10, 80, i -> attempt(controller, 1L, i+1L, null));
        results.clear();
        for (int concurrency : new int[]{1,10,30,60,100}) {
            load("personal_fast_mail", concurrency, 200, i -> attempt(controller,1L,i+1L,null));
        }
        for (int concurrency : new int[]{10,30,100}) {
            load("three_member_team_fast_mail", concurrency, 120, i -> attempt(controller,2L,3L*i+1001L,i+1L));
        }
        mailMs.set(100);
        load("personal_mail_100ms_per_recipient",100,100,i -> attempt(controller,1L,i+1L,null));
        mailMs.set(50);
        load("three_member_team_mail_50ms_per_recipient",60,60,i -> attempt(controller,2L,3L*i+1001L,i+1L));
        mailMs.set(0);
        load("personal_duplicate_same_user",60,60,i -> attempt(controller,1L,1L,null));
        admissionPreservesSharedConnections();
        crossContestBlocking();
        commitWindowDuplicate();
        overlappingMembers(false);
        overlappingMembers(true);
        capacityApproval();
        parallelApprovals();
        schoolAndSelfSignup();
        importLimitsAndConflicts();
        reapplicationPreservesFirstTime();
        activeTeamTakesPriorityOverCancelledHistory();
        sourceTeamIsOnlyProvenance();
        credentialRevocationAcrossEntryPoints();
        inactiveCredentialMigration();
        failedSchoolCancelPreservesCredentials();
        notificationReliability();
        slowNotificationDoesNotBlockSignup();
        parallelNotificationDelivery();
        queryPlans();
        var report = new LinkedHashMap<String,Object>();
        report.put("scope", "LOCAL Spring transactional controllers + real PostgreSQL + durable notification queue; excludes HTTP, gateway, login interceptor; SMTP simulated, no email sent");
        report.put("generatedAt",java.time.Instant.now().toString());
        report.put("database", jdbc.queryForObject("select version()",String.class));
        report.put("jvm",System.getProperty("java.version"));
        report.put("cpuCount",Runtime.getRuntime().availableProcessors());
        report.put("poolSize",pool.getMaximumPoolSize());
        report.put("poolTimeoutMs",pool.getConnectionTimeout());
        report.put("results",results);
        Path output=Path.of(System.getProperty("signup.audit.output","../output/signup-concurrency-audit.json")).toAbsolutePath();
        Files.createDirectories(output.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(),report);
        System.out.println("SIGNUP_AUDIT_REPORT="+output);
    }

    @Test
    void teamSignupWaitsForPriorCommit() throws Exception {
        createFixtures();
        var firstAtCommit = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        transactions.firstCommit.set(() -> {
            firstAtCommit.countDown();
            await(releaseFirst);
        });
        try {
            var first = workers.submit(() -> attempt(controller, 2, 1001, 1L));
            assertThat(firstAtCommit.await(5, TimeUnit.SECONDS)).isTrue();
            var second = workers.submit(() -> {
                secondStarted.countDown();
                return attempt(controller, 2, 1004, 2L);
            });
            assertThat(secondStarted.await(2, TimeUnit.SECONDS)).isTrue();
            try {
                Outcome early = second.get(3500, TimeUnit.MILLISECONDS);
                throw new AssertionError("Second signup finished before the first transaction committed: " + early.detail());
            } catch (TimeoutException stillWaiting) {
                releaseFirst.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS).kind()).isEqualTo("success");
            assertThat(second.get(5, TimeUnit.SECONDS).kind()).isEqualTo("success");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM signup_team", Integer.class)).isEqualTo(2);
        } finally {
            releaseFirst.countDown();
            transactions.firstCommit.set(null);
            workers.shutdownNow();
            workers.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    /** Regression assertions for every reproduced side effect. */
    @Test
    @EnabledIfSystemProperty(named = "signup.sideeffects", matches = "true")
    void reviewSideEffects() throws Exception {
        createFixtures();
        useIndependentReplicaGuard();
        var findings = new ArrayList<Map<String, Object>>();
        reviewCancelledTeamIdentity(findings);
        reviewObsoleteNotifications(findings);
        reviewImportPreview(findings);
        reviewSharedConnectionPool(findings);
        reviewReusedContestCredentials(findings);
        reviewRecreatedLegacySource(findings);
        reviewHistoricalRejudgeAfterAccountReassignment(findings);
        reviewQueuedNoticeAfterEmailReassignment(findings);
        var report = new LinkedHashMap<String, Object>();
        report.put("scope", "LOCAL synthetic PostgreSQL review reproductions; no production services or real email");
        report.put("generatedAt", java.time.Instant.now().toString());
        report.put("findings", findings);
        Path output = Path.of(System.getProperty("signup.sideeffects.output", "../output/signup-side-effects-recheck.json")).toAbsolutePath();
        Files.createDirectories(output.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        System.out.println("SIGNUP_SIDE_EFFECT_REVIEW=" + output);
    }

    private void reviewCancelledTeamIdentity(List<Map<String, Object>> findings) {
        reset();
        assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
        long originalId = jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class);
        LocalDateTime originalTime = jdbc.queryForObject("SELECT signup_time FROM signup_team", LocalDateTime.class);
        jdbc.update("UPDATE signup_team SET contest_account='synthetic-original-account',contest_password='synthetic-original-password'");
        assertThat(controller.cancel(Map.of("eventId", 2L), userRequest(1001)).getCode()).isEqualTo(200);
        jdbc.update("UPDATE team SET team_name='Synthetic Team 1' WHERE team_id=2");
        try {
            Outcome replacement = attempt(controller, 2, 1004, 2L);
            assertThat(replacement.kind).isEqualTo("business_rejection");
            assertThat(jdbc.queryForObject("SELECT source_team_id FROM signup_team", Long.class)).isEqualTo(1L);
            assertThat(controller.getSignupStatus(2L, userRequest(1004)).getData()).isEqualTo("none");
            assertThat(schoolController.schoolAdminSignup(Map.of("eventId", 2L, "teamIds", List.of(2L), "teamType", "official"), schoolRequest()).getData()).containsEntry("success", 0);
            jdbc.update("UPDATE team SET team_name='Synthetic Renamed Team' WHERE team_id=1");
            assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
            long reusedId = jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class);
            assertThat(reusedId).isEqualTo(originalId);
            var approved = controller.batchUpdateStatus(Map.of("eventId", 2L, "status", "approved", "signupIds", List.of(reusedId)));
            assertThat(approved.getCode()).isEqualTo(200);
            var originalInfo = controller.getMySignupDetail(2L, userRequest(1001)).getData();
            assertThat(originalInfo.getSignupTime()).isEqualTo(originalTime);
            assertThat(originalInfo.getTeamName()).isEqualTo("Synthetic Renamed Team");
            assertThat(originalInfo.getContestPassword()).isNull();
            findings.add(Map.of("scenario", "different_same_named_team_reuses_cancelled_signup", "reproduced", false,
                    "fixedWithSourceTeamId", true, "differentTeamRejected", true, "cancelledCredentialsCleared", true,
                    "sameSignupIdAndFirstTimeAfterRename", true));
        } finally {
            jdbc.update("UPDATE team SET team_name='Synthetic Team 2' WHERE team_id=2");
            jdbc.update("UPDATE team SET team_name='Synthetic Team 1' WHERE team_id=1");
        }
    }

    private void reviewObsoleteNotifications(List<Map<String, Object>> findings) throws Exception {
        reset();
        var delivered = new ArrayList<String>();
        doAnswer(call -> { delivered.add(call.getArgument(4)); return null; }).when(email)
                .sendEventSignupStatusToRecipient(anyString(), nullable(String.class), anyString(), nullable(String.class), anyString(), nullable(String.class));
        assertThat(attempt(controller, 1, 1, null).kind).isEqualTo("success");
        long id = jdbc.queryForObject("SELECT signup_id FROM signup_personal", Long.class);
        controller.batchUpdateStatus(Map.of("eventId", 1L, "status", "approved", "signupIds", List.of(id)));
        controller.cancel(Map.of("eventId", 1L), userRequest(1));
        assertThat(controller.getSignupStatus(1L, userRequest(1)).getData()).isEqualTo("cancelled");
        while (notificationTask.deliverOne()) { }
        assertThat(delivered).isEmpty();
        jdbc.update("INSERT INTO event_signup_notification(email,event_name,signup_status) VALUES('legacy@example.invalid','Legacy','approved')");
        jdbc.update("INSERT INTO event_signup_notification(event_id,signup_kind,signup_id,email,event_name,signup_status) VALUES(1,'personal',?,'stale@example.invalid','Stale','approved')",id);
        while (notificationTask.deliverOne()) { }
        assertThat(delivered).isEmpty();
        // A transition back to the same status must not resurrect the older message.
        assertThat(attempt(controller,1,1,null).kind).isEqualTo("success");
        controller.batchUpdateStatus(Map.of("eventId",1L,"status","approved","signupIds",List.of(id)));
        controller.batchUpdateStatus(Map.of("eventId",1L,"status","rejected","signupIds",List.of(id)));
        while (notificationTask.deliverOne()) { }
        assertThat(delivered).containsExactly("rejected");
        delivered.clear();
        assertThat(attempt(controller,2,1001,1L).kind).isEqualTo("success");
        long teamId=jdbc.queryForObject("SELECT signup_id FROM signup_team",Long.class);
        controller.batchUpdateStatus(Map.of("eventId",2L,"status","approved","signupIds",List.of(teamId)));
        schoolController.cancelSchoolSignups(Map.of("eventId",2L,"signupIds",List.of(teamId)),schoolRequest());
        while (notificationTask.deliverOne()) { }
        assertThat(delivered).isEmpty();
        findings.add(Map.of("scenario", "queued_success_notice_sent_after_cancellation", "reproduced", false,
                "currentStatus", "cancelled", "deliveredStatusesAfterCancel", List.copyOf(delivered)));
    }

    private void reviewImportPreview(List<Map<String, Object>> findings) {
        reset();
        assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
        long id = jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class);
        controller.batchUpdateStatus(Map.of("eventId", 2L, "status", "approved", "signupIds", List.of(id)));
        jdbc.update("UPDATE team_member SET member_id=1007 WHERE team_id=1 AND member_id=1003");
        jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=2 AND member_id=1005");
        try {
            String rows = "Synthetic Team 1\tofficial\nSynthetic Team 2\tofficial";
            var preview = controller.batchImport(Map.of("eventId", 2L, "content", rows, "preview", true)).getData();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail WHERE signup_team_id=? AND user_id=1003", Integer.class, id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM event_signup_notification", Integer.class)).isEqualTo(3);
            var imported = controller.batchImport(Map.of("eventId", 2L, "content", rows)).getData();
            assertThat(preview.get("success")).isEqualTo(2);
            assertThat(imported.get("success")).isEqualTo(2);
            findings.add(Map.of("scenario", "import_preview_uses_old_memberships", "reproduced", false,
                    "previewSuccess", preview.get("success"), "actualSuccess", imported.get("success")));
        } finally {
            jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=1 AND member_id=1007");
            jdbc.update("UPDATE team_member SET member_id=1005 WHERE team_id=2 AND member_id=1003");
        }
    }

    private void reviewSharedConnectionPool(List<Map<String, Object>> findings) throws Exception {
        reset();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(31);
        var requests = new ArrayList<Future<Outcome>>();
        transactions.firstCommit.set(() -> {
            reached.countDown();
            try { if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("review timeout"); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
        });
        try {
            var importing = workers.submit(() -> controller.batchImport(Map.of("eventId", 1L,
                    "content", "Synthetic University\tsynthetic-1\tSynthetic 1\tofficial")));
            assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 29; i++) {
                final long user = 10L + i;
                requests.add(workers.submit(() -> attempt(controller, 1, user, null)));
            }
            Thread.sleep(200); // Let all waiters reach the guard while the import still holds its transaction.
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
            Outcome unrelated = workers.submit(() -> attempt(replica, 3, 500, null)).get(5, TimeUnit.SECONDS);
            assertThat(unrelated.kind).isEqualTo("success");
            assertThat(unrelated.ms).isLessThan(1000);
            findings.add(Map.of("scenario", "slow_import_starves_shared_pool", "reproduced", false,
                    "eventLockHeldAt", "administrative import commit (injected delay)", "waitingSignupRequests", 29,
                    "sharedPoolSize", 30, "unrelatedContestOutcome", unrelated.kind, "unrelatedContestLatencyMs", round(unrelated.ms)));
            // Busy responses must be bounded and must never borrow a DB connection.
            long replyDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            for (var request : requests) {
                long remaining = Math.max(0, replyDeadline - System.nanoTime());
                Outcome response = request.get(remaining, TimeUnit.NANOSECONDS);
                assertThat(response.kind()).isEqualTo("business_rejection");
                assertThat(response.detail()).startsWith("429 ");
            }
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
            release.countDown();
            assertThat(importing.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(200);
        } finally {
            release.countDown();
            transactions.firstCommit.set(null);
            workers.shutdownNow();
            workers.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private void reviewReusedContestCredentials(List<Map<String, Object>> findings) {
        reset();
        assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
        long originalId = jdbc.queryForObject("SELECT signup_id FROM signup_team WHERE source_team_id=1", Long.class);
        controller.importCredentials(Map.of("eventId", 2L, "content", "Synthetic Team 1\t\t\tsynthetic-reused-account\tsynthetic-secret-a\tA1"));
        controller.batchUpdateStatus(Map.of("eventId", 2L, "status", "approved", "signupIds", List.of(originalId)));
        controller.cancel(Map.of("eventId", 2L), userRequest(1001));
        assertThat(attempt(controller, 2, 1004, 2L).kind).isEqualTo("success");
        long reassignedId = jdbc.queryForObject("SELECT signup_id FROM signup_team WHERE source_team_id=2", Long.class);
        controller.importCredentials(Map.of("eventId", 2L, "content", "Synthetic Team 2\t\t\tsynthetic-reused-account\tsynthetic-secret-b\tB1"));
        assertThat(controller.batchUpdateStatus(Map.of("eventId", 2L, "status", "approved", "signupIds", List.of(reassignedId))).getCode()).isEqualTo(200);
        long boardId = createAuditBoard(2L, "Synthetic identity review board");
        boardService.processExternalProblemsBatch(boardId, List.of(Map.of("display_id", "A", "title", "Synthetic problem", "score", 100)), true);
        var payload = Map.<String, Object>of("username", "synthetic-reused-account", "problem", "A", "status", "Accepted", "score", 100,
                "code", "synthetic code", "language", "cpp", "rid", "review-rejudge", "submit_time", "2026-10-20 12:00:00");
        assertThat(boardService.processExternalSubmissionsBatch(boardId, List.of(payload))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT signup_team_id FROM submit_record WHERE rid='review-rejudge'", Long.class)).isEqualTo(reassignedId);
        assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
        assertThat(controller.batchUpdateStatus(Map.of("eventId", 2L, "status", "approved", "signupIds", List.of(originalId))).getCode()).isEqualTo(200);
        int activeOwners = jdbc.queryForObject("SELECT count(*) FROM signup_team WHERE status='approved' AND contest_account='synthetic-reused-account'", Integer.class);
        assertThat(activeOwners).isEqualTo(1);
        // There is no ORDER BY in account mapping. A valid physical reordering exposes
        // that rejudges choose an arbitrary owner instead of rejecting duplicate accounts.
        jdbc.execute("CREATE INDEX IF NOT EXISTS review_signup_physical_order ON signup_team(signup_id DESC)");
        jdbc.execute("CLUSTER signup_team USING review_signup_physical_order");
        assertThat(boardService.processExternalSubmissionsBatch(boardId, List.of(payload))).isEqualTo(1);
        long rejudgedOwner = jdbc.queryForObject("SELECT signup_team_id FROM submit_record WHERE rid='review-rejudge'", Long.class);
        assertThat(rejudgedOwner).isEqualTo(reassignedId);
        findings.add(Map.of("scenario", "cancel_reapply_duplicates_account_and_reassigns_external_submission", "reproduced", false, "fixedWithCredentialRevocation", true,
                "approvedOwnersForOneAccount", activeOwners, "correctOwnerBeforeReapplication", reassignedId,
                "submissionOwnerAfterRejudge", rejudgedOwner, "physicalReorderingInjected", true));
    }

    private void reviewRecreatedLegacySource(List<Map<String, Object>> findings) throws IOException {
        reset();
        // Model a historical signup whose real source was team 1. The old schema did
        // not store that ID. Its captain later creates team 999 with the same name.
        jdbc.update("INSERT INTO signup_team(event_id,team_name,status,signup_time) VALUES(2,'Synthetic Team 1','cancelled','2026-01-01 00:00:00')");
        long legacyId = jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class);
        jdbc.update("INSERT INTO signup_team_detail(signup_team_id,user_id,member_order) VALUES(?,1001,0),(?,1002,1),(?,1003,2)", legacyId, legacyId, legacyId);
        jdbc.update("DELETE FROM team_member WHERE team_id=1");
        jdbc.update("DELETE FROM team WHERE team_id=1");
        jdbc.update("INSERT INTO team(team_id,team_name,leader_id) VALUES(999,'Synthetic Team 1',1001)");
        jdbc.update("INSERT INTO team_member(team_id,member_id,status) VALUES(999,1002,'1'),(999,1003,'1')");
        try {
            jdbc.execute(Files.readString(Path.of("../SQL/migration_signup_team_identity.sql")));
            Long assignedSource = jdbc.queryForObject("SELECT source_team_id FROM signup_team", Long.class);
            assertThat(assignedSource).isNull();
            assertThat(attempt(controller, 2, 1001, 999L).kind).isEqualTo("business_rejection");
            assertThat(jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class)).isEqualTo(legacyId);
            findings.add(Map.of("scenario", "legacy_name_captain_match_misidentifies_recreated_team", "reproduced", false,
                    "knownOriginalSourceId", 1, "recreatedSourceId", 999, "legacyMappingLeftUnassigned", assignedSource == null,
                    "differentSourceInheritedOriginalSignup", false));
        } finally {
            jdbc.update("DELETE FROM team_member WHERE team_id=999");
            jdbc.update("DELETE FROM team WHERE team_id=999");
            jdbc.update("INSERT INTO team(team_id,team_name,leader_id) VALUES(1,'Synthetic Team 1',1001)");
            jdbc.update("INSERT INTO team_member(team_id,member_id,status) VALUES(1,1002,'1'),(1,1003,'1')");
        }
    }

    private void reviewHistoricalRejudgeAfterAccountReassignment(List<Map<String,Object>> findings) {
        for (boolean team : List.of(false,true)) {
            reset();
            long event=team?2:1, firstUser=team?1001:1, secondUser=team?1004:2;
            String table=team?"signup_team":"signup_personal", ownerColumn=team?"signup_team_id":"user_id";
            assertThat(attempt(controller,event,firstUser,team?1L:null).kind).isEqualTo("success");
            long firstId=jdbc.queryForObject("SELECT signup_id FROM "+table,Long.class);
            String firstCredentials=team?"Synthetic Team 1\t\t\taccount-history\tsynthetic-secret\tA1"
                    :"Synthetic University\tsynthetic-1\taccount-history\tsynthetic-secret\tA1";
            assertThat(controller.importCredentials(Map.of("eventId",event,"content",firstCredentials)).getData()).containsEntry("success",1);
            assertThat(controller.batchUpdateStatus(Map.of("eventId",event,"status","approved","signupIds",List.of(firstId))).getCode()).isEqualTo(200);
            long board = createAuditBoard(event, "Synthetic historic ownership");
            boardService.processExternalProblemsBatch(board,List.of(Map.of("display_id","A","title","Synthetic problem","score",100)), true);
            var payload=Map.<String,Object>of("username","account-history","problem","A","status","Accepted","score",100,
                    "rid","history-before-cancel","submit_time","2026-10-20 12:00:00");
            assertThat(boardService.processExternalSubmissionsBatch(board,List.of(payload))).isEqualTo(1);
            long originalOwner=jdbc.queryForObject("SELECT "+ownerColumn+" FROM submit_record",Long.class);
            assertThat(controller.cancel(Map.of("eventId",event),userRequest(firstUser)).getCode()).isEqualTo(200);
            assertThat(attempt(controller,event,secondUser,team?2L:null).kind).isEqualTo("success");
            long secondId=jdbc.queryForObject("SELECT max(signup_id) FROM "+table,Long.class);
            String secondCredentials=team?"Synthetic Team 2\t\t\taccount-history\tsynthetic-secret\tB1"
                    :"Synthetic University\tsynthetic-2\taccount-history\tsynthetic-secret\tB1";
            assertThat(controller.importCredentials(Map.of("eventId",event,"content",secondCredentials)).getData()).containsEntry("success",1);
            assertThat(controller.batchUpdateStatus(Map.of("eventId",event,"status","approved","signupIds",List.of(secondId))).getCode()).isEqualTo(200);
            assertThat(boardService.processExternalSubmissionsBatch(board,List.of(payload))).isEqualTo(1);
            long ownerAfter=jdbc.queryForObject("SELECT "+ownerColumn+" FROM submit_record",Long.class);
            assertThat(ownerAfter).isEqualTo(team?secondId:secondUser);
            assertThat(ownerAfter).isNotEqualTo(originalOwner);
            findings.add(Map.of("scenario",team?"historical_team_submission_moves_after_account_reassignment":"historical_personal_submission_moves_after_account_reassignment",
                    "reproduced",true,"originalOwner",originalOwner,"ownerAfterRejudge",ownerAfter));
        }
    }

    private long createAuditBoard(long eventId, String name) {
        LocalDateTime start = jdbc.queryForObject("SELECT event_start FROM event WHERE event_id = ?", LocalDateTime.class, eventId);
        LocalDateTime end = jdbc.queryForObject("SELECT event_end FROM event WHERE event_id = ?", LocalDateTime.class, eventId);
        return boardService.createBoard(eventId, name, start, end, end.minusHours(1)).getBoardId();
    }

    private void reviewQueuedNoticeAfterEmailReassignment(List<Map<String,Object>> findings) throws Exception {
        reset();
        assertThat(attempt(controller,1,1,null).kind).isEqualTo("success");
        // An authenticated email change frees the old address, which can then be
        // registered by a different account before the queued notice is delivered.
        jdbc.update("UPDATE users SET email='changed-1@example.invalid' WHERE user_id=1");
        jdbc.update("UPDATE users SET email='audit-1@example.invalid' WHERE user_id=2");
        var captured = new AtomicReference<Notification>();
        var inboxMapper = mock(com.cwnupaa.backend.mapper.NotificationMapper.class);
        when(inboxMapper.insert(any(Notification.class))).thenAnswer(call -> { captured.set(call.getArgument(0)); return 1; });
        var inbox = new NotificationService();
        org.springframework.test.util.ReflectionTestUtils.setField(inbox,"userMapper",users);
        org.springframework.test.util.ReflectionTestUtils.setField(inbox,"notificationMapper",inboxMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(inbox,"sseNotificationManager",mock(com.cwnupaa.backend.manager.SseNotificationManager.class));
        var sender = mock(org.springframework.mail.javamail.JavaMailSender.class);
        var message = new jakarta.mail.internet.MimeMessage(jakarta.mail.Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(message);
        var config = mock(SystemConfigService.class);
        when(config.getSmtpConfig()).thenReturn(new com.cwnupaa.backend.dto.SmtpConfigDTO());
        var realEmail = new EmailService();
        org.springframework.test.util.ReflectionTestUtils.setField(realEmail,"defaultMailSender",sender);
        org.springframework.test.util.ReflectionTestUtils.setField(realEmail,"systemConfigService",config);
        org.springframework.test.util.ReflectionTestUtils.setField(realEmail,"notificationService",inbox);
        org.springframework.test.util.ReflectionTestUtils.setField(realEmail,"defaultFromEmail","sender@example.invalid");
        var delivery = new EventSignupNotificationTask(jdbc,realEmail);
        try {
            assertThat(delivery.deliverOne()).isTrue();
            verify(sender).send(message); // Mock transport: no real email leaves this machine.
            assertThat(message.getAllRecipients()[0].toString()).isEqualTo("audit-1@example.invalid");
            assertThat(captured.get()).isNotNull();
            assertThat(captured.get().getReceiverId()).isEqualTo(2L);
            findings.add(Map.of("scenario","queued_signup_notice_follows_reassigned_email_to_another_user","reproduced",true,
                    "signupOwner",1,"inboxRecipient",captured.get().getReceiverId(),"mockSmtpUsed",true));
        } finally {
            delivery.destroy();
            jdbc.update("UPDATE users SET email='audit-2@example.invalid' WHERE user_id=2");
            jdbc.update("UPDATE users SET email='audit-1@example.invalid' WHERE user_id=1");
        }
    }

    private void createFixtures() throws IOException {
        jdbc.execute("DROP SCHEMA public CASCADE"); jdbc.execute("CREATE SCHEMA public");
        for (Class<?> type : List.of(Event.class,Term.class,Users.class,Team.class,TeamMember.class,SignupPersonal.class,SignupTeam.class,SignupTeamDetail.class,University.class,School.class,Major.class,SchoolAdminApplication.class,ExternalBoard.class,EventProblem.class,SubmitRecord.class)) {
            var info=TableInfoHelper.getTableInfo(type);
            var columns=new ArrayList<String>(); columns.add(info.getKeyColumn()+" BIGSERIAL PRIMARY KEY");
            for (var field:info.getFieldList()) {
                Class<?> value=field.getPropertyType();
                String sqlType=value==Long.class?"BIGINT":value==Integer.class?"INTEGER":value==Boolean.class?"BOOLEAN":value==LocalDateTime.class?"TIMESTAMP":"TEXT";
                columns.add(field.getColumn()+" "+sqlType);
            }
            jdbc.execute("CREATE TABLE "+info.getTableName()+" ("+String.join(",",columns)+")");
        }
        String notificationSchema = Files.readString(Path.of("../SQL/migration_signup_notifications.sql"));
        jdbc.execute(notificationSchema);
        // Verify the incremental migration can safely be applied again.
        jdbc.execute(notificationSchema);
        jdbc.execute(Files.readString(Path.of("../SQL/migration_signup_team_identity.sql")));
        jdbc.execute(Files.readString(Path.of("../SQL/migration_external_board_reactions_balloons.sql")));
        jdbc.execute(Files.readString(Path.of("../SQL/migration_external_board_problem_sync.sql")));
        jdbc.execute("ALTER TABLE signup_personal ADD CONSTRAINT uk_sp_event_user UNIQUE(event_id,user_id)");
        jdbc.execute("ALTER TABLE signup_team ADD CONSTRAINT uk_st_event_team_name UNIQUE(event_id,team_name)");
        jdbc.execute("ALTER TABLE signup_team_detail ADD CONSTRAINT uk_std_team_user UNIQUE(signup_team_id,user_id)");
        jdbc.execute("ALTER TABLE signup_team_detail ADD FOREIGN KEY(signup_team_id) REFERENCES signup_team(signup_id) ON DELETE CASCADE");
        jdbc.execute("CREATE INDEX idx_std_signup_order ON signup_team_detail(signup_team_id,member_order,detail_id)");
        jdbc.execute("ALTER TABLE signup_personal ADD FOREIGN KEY(event_id) REFERENCES event(event_id)");
        jdbc.execute("ALTER TABLE signup_personal ADD FOREIGN KEY(user_id) REFERENCES users(user_id)");
        jdbc.execute("ALTER TABLE signup_team ADD FOREIGN KEY(event_id) REFERENCES event(event_id)");
        jdbc.execute("ALTER TABLE signup_team_detail ADD FOREIGN KEY(user_id) REFERENCES users(user_id)");
        jdbc.execute("ALTER TABLE signup_personal ADD FOREIGN KEY(created_by_user_id) REFERENCES users(user_id)");
        jdbc.execute("ALTER TABLE signup_team ADD FOREIGN KEY(created_by_user_id) REFERENCES users(user_id)");

        jdbc.execute("INSERT INTO users(user_id,real_name,email,account_status,id_photo_file_id,gender) SELECT i,'Synthetic '||i,'audit-'||i||'@example.invalid','normal',1,1 FROM generate_series(1,10000) i");
        jdbc.execute("INSERT INTO university(university_id,university_name) VALUES(1,'Synthetic University')");
        jdbc.execute("INSERT INTO school(school_id,university_id,school_name) VALUES(1,1,'Synthetic College')");
        jdbc.execute("INSERT INTO major(major_id,school_id,major_name) VALUES(1,1,'Synthetic Major')");
        jdbc.execute("UPDATE users SET major_id=1,role='student',number_id='synthetic-'||user_id");
        jdbc.execute("INSERT INTO school_admin_application(user_id,university_id,status) VALUES(9999,1,'approved')");
        jdbc.execute("INSERT INTO event(event_id,name,type,is_team,min_member,max_member,signup_start,signup_end,event_start,event_end,max_signup,status) VALUES(1,'Audit Personal','XCPC',0,1,1,now()-interval '1 day',now()+interval '1 day',now()+interval '2 days',now()+interval '3 days',100000,1),(2,'Audit Teams','XCPC',1,3,3,now()-interval '1 day',now()+interval '1 day',now()+interval '2 days',now()+interval '3 days',100000,1),(3,'Audit Other Contest','XCPC',0,1,1,now()-interval '1 day',now()+interval '1 day',now()+interval '2 days',now()+interval '3 days',100000,1)");
        jdbc.execute("INSERT INTO team(team_id,team_name,leader_id) SELECT i,'Synthetic Team '||i,1001+3*(i-1) FROM generate_series(1,120) i");
        jdbc.execute("INSERT INTO team_member(team_id,member_id,status) SELECT i,1001+3*(i-1)+j,'1' FROM generate_series(1,120) i CROSS JOIN generate_series(1,2) j");
    }
    private void reset() {
        // Wait for any simulated background sends before resetting fixtures.
        jdbc.execute("TRUNCATE submit_record,event_problem,external_board,signup_team_detail,signup_team,signup_personal,event_signup_notification RESTART IDENTITY CASCADE");
        queryCounter.count.set(0);
    }
    private Outcome attempt(EventController target,long event,long user,Long team) {
        long started=System.nanoTime();
        try {
            var request=new MockHttpServletRequest(); var identity=new UserProfileVO(); identity.setUserId(user); request.setAttribute("user",identity);
            Map<String,Object> payload=new HashMap<>(); payload.put("eventId",event); payload.put("teamType","official"); if(team!=null)payload.put("teamId",team);
            Result<String> response=target.signup(payload,request);
            return new Outcome(elapsed(started),response.getCode()==200?"success":"business_rejection",
                    response.getCode()+" "+response.getMsg());
        } catch(Throwable error) {
            String kind=error.getClass().getSimpleName(); Throwable cause=error;
            while(cause.getCause()!=null)cause=cause.getCause();
            if(cause instanceof SQLTransientConnectionException || String.valueOf(cause.getMessage()).contains("Connection is not available"))kind="connection_timeout";
            return new Outcome(elapsed(started),kind,String.valueOf(cause.getMessage()).split("\n")[0]);
        }
    }
    private void load(String name,int concurrency,int requests,IntFunction<Outcome> work) throws Exception {
        reset(); var threads=Executors.newFixedThreadPool(concurrency);
        var start=new CountDownLatch(1); var ready=new CountDownLatch(Math.min(concurrency,requests));
        var futures=new ArrayList<Future<Outcome>>(); var monitor=Executors.newSingleThreadScheduledExecutor();
        AtomicInteger maxActive=new AtomicInteger(),maxWaiting=new AtomicInteger(),maxBlocked=new AtomicInteger();
        monitor.scheduleAtFixedRate(()->{
            var state=pool.getHikariPoolMXBean();
            maxActive.accumulateAndGet(state.getActiveConnections(),Math::max);
            maxWaiting.accumulateAndGet(state.getThreadsAwaitingConnection(),Math::max);
            int blocked=(int)Thread.getAllStackTraces().keySet().stream().filter(t->t.getState()==Thread.State.BLOCKED).count();
            maxBlocked.accumulateAndGet(blocked,Math::max);
        },0,25,TimeUnit.MILLISECONDS);
        try {
            for(int i=0;i<requests;i++) { final int index=i; futures.add(threads.submit(()->{ready.countDown();start.await();return work.apply(index);})); }
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue(); long began=System.nanoTime(); start.countDown();
            if (mailMs.get() > 0) monitor.scheduleAtFixedRate(notificationTask::dispatch, 5, 50, TimeUnit.MILLISECONDS);
            var outcomes=new ArrayList<Outcome>(); for(var future:futures)outcomes.add(future.get(45,TimeUnit.SECONDS));
            double seconds=elapsed(began)/1000; var times=outcomes.stream().mapToDouble(Outcome::ms).sorted().toArray();
            var counts=new TreeMap<String,Long>();outcomes.forEach(o->counts.merge(o.kind(),1L,Long::sum));
            Map<String,Object> row=new LinkedHashMap<>();row.put("scenario",name);row.put("concurrency",concurrency);row.put("requests",requests);
            row.put("elapsedSeconds",round(seconds));row.put("requestsPerSecond",round(requests/seconds));row.put("successfulSignupsPerSecond",round(counts.getOrDefault("success",0L)/seconds));
            row.put("p50Ms",percentile(times,.50));row.put("p95Ms",percentile(times,.95));row.put("maxMs",round(times[times.length-1]));row.put("outcomes",counts);
            row.put("mybatisStatements",queryCounter.count.get());row.put("maxActiveConnections",maxActive.get());row.put("maxWaitingForConnection",maxWaiting.get());row.put("maxBlockedThreads",maxBlocked.get());
            row.put("exampleErrors",outcomes.stream().filter(o->!o.kind.equals("success")&&!o.kind.equals("business_rejection")).map(Outcome::detail).distinct().limit(3).toList());
            row.put("rejectionReasons",outcomes.stream().filter(o->o.kind.equals("business_rejection"))
                    .collect(java.util.stream.Collectors.groupingBy(Outcome::detail, java.util.stream.Collectors.counting())));
            row.put("queuedNotifications", jdbc.queryForObject("SELECT count(*) FROM event_signup_notification",Integer.class));
            results.add(row);System.out.println("SIGNUP_AUDIT "+new ObjectMapper().writeValueAsString(row));
            if (!name.equals("personal_duplicate_same_user")) assertThat(counts).containsOnlyKeys("success");
            else assertThat(counts).containsEntry("success",1L).containsEntry("business_rejection",59L);
        } finally {start.countDown();threads.shutdownNow();monitor.shutdownNow();monitor.awaitTermination(2,TimeUnit.SECONDS);awaitDeliveryIdle();}
    }
    private void crossContestBlocking() throws Exception {
        reset();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        transactions.firstCommit.set(()->{entered.countDown();await(release);});
        try {
            var first=workers.submit(()->attempt(controller,1,1,null));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var second=workers.submit(()->attempt(controller,3,2,null));
            var other=second.get(2,TimeUnit.SECONDS);
            assertThat(other.kind).isEqualTo("success");
            assertThat(first.isDone()).isFalse();
            release.countDown();first.get(5,TimeUnit.SECONDS);
            results.add(Map.of("scenario","different_contests_independent_during_commit","secondContestLatencyMs",round(other.ms),"completedBeforeFirstContestCommit",true));
        } finally {release.countDown();transactions.firstCommit.set(null);workers.shutdownNow();}
    }
    private void commitWindowDuplicate() throws Exception {
        reset();var reached=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        transactions.firstCommit.set(()->{reached.countDown();await(release);});
        try {
            var first=workers.submit(()->attempt(controller,1,1,null));assertThat(reached.await(5,TimeUnit.SECONDS)).isTrue();
            var second=workers.submit(()->attempt(controller,1,1,null));Thread.sleep(200);release.countDown();
            Outcome a=first.get(5,TimeUnit.SECONDS),b=second.get(5,TimeUnit.SECONDS);
            assertThat(a.kind).isEqualTo("success");
            assertThat(b.kind).isEqualTo("business_rejection");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_personal",Integer.class)).isEqualTo(1);
            results.add(Map.of("scenario","same_user_commit_window_injected_200ms","first",a.kind,"second",b.kind,"persistedRows",jdbc.queryForObject("SELECT count(*) FROM signup_personal",Integer.class),"secondError",b.detail));
        } finally {release.countDown();transactions.firstCommit.set(null);workers.shutdownNow();}
    }
    private void overlappingMembers(boolean twoControllers) throws Exception {
        reset();jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=2 AND member_id=1005");
        var reached=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        transactions.firstCommit.set(()->{reached.countDown();await(release);});
        try {
            var first=workers.submit(()->attempt(controller,2,1001,1L));assertThat(reached.await(5,TimeUnit.SECONDS)).isTrue();
            var second=workers.submit(()->attempt(twoControllers?replica:controller,2,1004,2L));
            Outcome b;
            Thread.sleep(200);
            assertThat(second.isDone()).isFalse();
            release.countDown();
            b=second.get(5,TimeUnit.SECONDS);
            Outcome a=first.get(5,TimeUnit.SECONDS);
            int memberships=jdbc.queryForObject("SELECT count(*) FROM signup_team_detail d JOIN signup_team s ON s.signup_id=d.signup_team_id WHERE s.event_id=2 AND d.user_id=1003 AND s.status IN ('pending','approved')",Integer.class);
            assertThat(a.kind).isEqualTo("success");
            assertThat(b.kind).isEqualTo("business_rejection");
            assertThat(memberships).isEqualTo(1);
            results.add(Map.of("scenario",twoControllers?"overlapping_member_two_controller_instances":"overlapping_member_single_instance_commit_window","first",a.kind,"second",b.kind,"activeMembershipsForSharedUser",memberships,"invariantViolated",memberships>1));
        } finally {release.countDown();transactions.firstCommit.set(null);workers.shutdownNow();jdbc.update("UPDATE team_member SET member_id=1005 WHERE team_id=2 AND member_id=1003");}
    }
    private void capacityApproval() {
        reset();jdbc.update("UPDATE event SET max_signup=1 WHERE event_id=1");
        try {
            Outcome a=attempt(controller,1,1,null),b=attempt(controller,1,2,null);
            var ids=jdbc.queryForList("SELECT signup_id FROM signup_personal",Long.class);
            var approved=controller.batchUpdateStatus(Map.of("eventId",1L,"status","approved","signupIds",ids));
            int count=jdbc.queryForObject("SELECT count(*) FROM signup_personal WHERE status='approved'",Integer.class);
            assertThat(approved.getCode()).isNotEqualTo(200);
            assertThat(count).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_personal WHERE status='pending'",Integer.class)).isEqualTo(2);
            results.add(Map.of("scenario","capacity_one_then_batch_approve","first",a.kind,"second",b.kind,"approvalCode",approved.getCode(),"maxSignup",1,"approved",count,"invariantViolated",count>1));
        } finally {jdbc.update("UPDATE event SET max_signup=100000 WHERE event_id=1");}
    }
    private void parallelApprovals() throws Exception {
        reset();jdbc.update("UPDATE event SET max_signup=1 WHERE event_id=1");
        var workers=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try {
            attempt(controller,1,1,null);attempt(controller,1,2,null);
            var ids=jdbc.queryForList("SELECT signup_id FROM signup_personal ORDER BY signup_id",Long.class);
            var one=workers.submit(()->{start.await();return controller.batchUpdateStatus(Map.of("eventId",1L,"status","approved","signupIds",List.of(ids.get(0))));});
            var two=workers.submit(()->{start.await();return replica.batchUpdateStatus(Map.of("eventId",1L,"status","approved","signupIds",List.of(ids.get(1))));});
            start.countDown();
            List<Integer> codes=List.of(one.get(5,TimeUnit.SECONDS).getCode(),two.get(5,TimeUnit.SECONDS).getCode());
            assertThat(codes.stream().filter(code->code==200).count()).isEqualTo(1);
            int count=jdbc.queryForObject("SELECT count(*) FROM signup_personal WHERE status='approved'",Integer.class);
            assertThat(count).isEqualTo(1);
            results.add(Map.of("scenario","capacity_one_parallel_approvals_two_instances","approved",count,"codes",codes));
            // An ID from another event must never be changed under the wrong event lock.
            attempt(controller,3,3,null);
            long foreignId=jdbc.queryForObject("SELECT signup_id FROM signup_personal WHERE event_id=3",Long.class);
            assertThat(controller.batchUpdateStatus(Map.of("eventId",1L,"status","approved","signupIds",List.of(foreignId))).getCode()).isNotEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT status FROM signup_personal WHERE signup_id=?",String.class,foreignId)).isEqualTo("pending");
        } finally {start.countDown();workers.shutdownNow();jdbc.update("UPDATE event SET max_signup=100000 WHERE event_id=1");}
    }

    private MockHttpServletRequest schoolRequest() {
        var request=new MockHttpServletRequest();var user=new UserProfileVO();
        user.setUserId(9999L);user.setRole("school_admin");user.setAccountStatus("normal");request.setAttribute("user",user);return request;
    }

    private void schoolAndSelfSignup() throws Exception {
        reset();jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=2 AND member_id=1005");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        transactions.firstCommit.set(()->{entered.countDown();await(release);});
        try {
            var first=workers.submit(()->attempt(controller,2,1001,1L));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var second=workers.submit(()->schoolController.schoolAdminSignup(Map.of("eventId",2L,"teamIds",List.of(2L),"teamType","official"),schoolRequest()));
            Thread.sleep(200);assertThat(second.isDone()).isFalse();release.countDown();
            assertThat(first.get(5,TimeUnit.SECONDS).kind).isEqualTo("success");
            var result=second.get(5,TimeUnit.SECONDS);
            assertThat(result.getData()).containsEntry("success",0).containsEntry("failure",1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team",Integer.class)).isEqualTo(1);
            results.add(Map.of("scenario","self_and_school_signup_shared_member","schoolSuccess",result.getData().get("success"),"persistedTeams",1));
            long signupId=jdbc.queryForObject("SELECT signup_id FROM signup_team",Long.class);
            controller.batchUpdateStatus(Map.of("eventId",2L,"status","rejected","signupIds",List.of(signupId)));
            // A rejected team cannot be reactivated once another team has taken its member.
            assertThat(schoolController.schoolAdminSignup(Map.of("eventId",2L,"teamIds",List.of(2L),"teamType","official"),schoolRequest()).getData()).containsEntry("success",1);
            assertThat(schoolController.reapplySchoolSignups(Map.of("eventId",2L,"signupIds",List.of(signupId)),schoolRequest()).getData()).containsEntry("success",0).containsEntry("failure",1);
        } finally {release.countDown();transactions.firstCommit.set(null);workers.shutdownNow();jdbc.update("UPDATE team_member SET member_id=1005 WHERE team_id=2 AND member_id=1003");}
    }

    private void importLimitsAndConflicts() {
        reset();jdbc.update("UPDATE event SET max_signup=1 WHERE event_id=1");
        try {
            String content="Synthetic University\tsynthetic-1\tSynthetic 1\tofficial\nSynthetic University\tsynthetic-2\tSynthetic 2\tofficial";
            var preview=controller.batchImport(Map.of("eventId",1L,"content",content,"preview",true));
            assertThat(preview.getData()).containsEntry("success",1).containsEntry("failure",1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_personal",Integer.class)).isZero();
            var imported=controller.batchImport(Map.of("eventId",1L,"content",content));
            assertThat(imported.getData()).containsEntry("success",1).containsEntry("failure",1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_personal WHERE status='approved'",Integer.class)).isEqualTo(1);
            results.add(Map.of("scenario","import_respects_capacity_and_preview","approved",1,"previewFailures",1,"importFailures",1));
        } finally {jdbc.update("UPDATE event SET max_signup=100000 WHERE event_id=1");}
        reset();jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=2 AND member_id=1005");
        try {
            assertThat(attempt(controller,2,1001,1L).kind).isEqualTo("success");
            var imported=controller.batchImport(Map.of("eventId",2L,"content","Synthetic Team 2\tofficial"));
            assertThat(imported.getData()).containsEntry("success",0).containsEntry("failure",1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team",Integer.class)).isEqualTo(1);
        } finally {jdbc.update("UPDATE team_member SET member_id=1005 WHERE team_id=2 AND member_id=1003");}
    }

    private MockHttpServletRequest userRequest(long userId) {
        var request = new MockHttpServletRequest();
        var user = new UserProfileVO();
        user.setUserId(userId);
        request.setAttribute("user", user);
        return request;
    }

    private void assertFirstSignup(String table, long id, String status, LocalDateTime firstTime) {
        // Table names are fixed test constants, never request input.
        assertThat(jdbc.queryForObject("SELECT status FROM " + table + " WHERE signup_id=?", String.class, id)).isEqualTo(status);
        assertThat(jdbc.queryForObject("SELECT signup_time FROM " + table + " WHERE signup_id=?", LocalDateTime.class, id)).isEqualTo(firstTime);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).isEqualTo(1);
    }

    private void reapplicationPreservesFirstTime() {
        LocalDateTime firstTime = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123456000);
        for (boolean team : List.of(false, true)) {
            reset();
            long eventId = team ? 2L : 1L;
            long userId = team ? 1001L : 1L;
            String table = team ? "signup_team" : "signup_personal";
            assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
            long id = jdbc.queryForObject("SELECT signup_id FROM " + table, Long.class);
            assertThat(jdbc.queryForObject("SELECT signup_time FROM " + table, LocalDateTime.class)).isNotNull();
            jdbc.update("UPDATE " + table + " SET signup_time=?", firstTime);
            // Repeated self-service cancellation must retain the same row and timestamp.
            for (int i = 0; i < 2; i++) {
                assertThat(controller.cancel(Map.of("eventId", eventId), userRequest(userId)).getCode()).isEqualTo(200);
                assertFirstSignup(table, id, "cancelled", firstTime);
                if (team) assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail", Integer.class)).isEqualTo(3);
                assertThat(controller.getSignupStatus(eventId, userRequest(userId)).getData()).isEqualTo("cancelled");
                assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
                assertFirstSignup(table, id, "pending", firstTime);
                assertThat(controller.getMySignupDetail(eventId, userRequest(userId)).getData().getSignupTime()).isEqualTo(firstTime);
            }
            // Administrator cancellation follows the same retention rule.
            assertThat(controller.batchUpdateStatus(Map.of("eventId", eventId, "status", "cancelled", "signupIds", List.of(id))).getCode()).isEqualTo(200);
            assertFirstSignup(table, id, "cancelled", firstTime);
            assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
            assertFirstSignup(table, id, "pending", firstTime);
            // School admins can register again or use their explicit reapply action.
            assertThat(schoolController.cancelSchoolSignups(Map.of("eventId", eventId, "signupIds", List.of(id)), schoolRequest()).getCode()).isEqualTo(200);
            assertFirstSignup(table, id, "cancelled", firstTime);
            var registration = new HashMap<String, Object>();
            registration.put("eventId", eventId);
            registration.put("teamType", "official");
            registration.put(team ? "teamIds" : "userIds", List.of(team ? 1L : userId));
            assertThat(schoolController.schoolAdminSignup(registration, schoolRequest()).getData()).containsEntry("success", 1);
            assertFirstSignup(table, id, "pending", firstTime);
            assertThat(schoolController.cancelSchoolSignups(Map.of("eventId", eventId, "signupIds", List.of(id)), schoolRequest()).getCode()).isEqualTo(200);
            assertThat(schoolController.reapplySchoolSignups(Map.of("eventId", eventId, "signupIds", List.of(id)), schoolRequest()).getData()).containsEntry("success", 1);
            assertFirstSignup(table, id, "pending", firstTime);
            // Importing a retained application must also preserve its original time.
            assertThat(controller.batchUpdateStatus(Map.of("eventId", eventId, "status", "cancelled", "signupIds", List.of(id))).getCode()).isEqualTo(200);
            String content = team ? "Synthetic Team 1\tofficial" : "Synthetic University\tsynthetic-1\tSynthetic 1\tofficial";
            assertThat(controller.batchImport(Map.of("eventId", eventId, "content", content)).getData()).containsEntry("success", 1);
            assertFirstSignup(table, id, "approved", firstTime);
            assertThat(controller.cancel(Map.of("eventId", eventId), userRequest(userId)).getCode()).isEqualTo(200);
            assertFirstSignup(table, id, "cancelled", firstTime);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE status IN ('pending','approved')", Integer.class)).isZero();
            results.add(Map.of("scenario", team ? "team_reapplication_preserves_first_signup_time" : "personal_reapplication_preserves_first_signup_time",
                    "selfCancelAndReapply", true, "adminCancelAndReapply", true, "schoolRegisterAndReapply", true, "importPreservedTime", true));
        }
    }

    private void activeTeamTakesPriorityOverCancelledHistory() {
        reset();
        jdbc.update("UPDATE team_member SET member_id=1003 WHERE team_id=2 AND member_id=1005");
        try {
            assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
            jdbc.update("UPDATE signup_team SET signup_time='2026-01-01 00:00:00'");
            controller.cancel(Map.of("eventId", 2L), userRequest(1001));
            assertThat(attempt(controller, 2, 1004, 2L).kind).isEqualTo("success");
            jdbc.update("UPDATE signup_team SET signup_time='2026-02-01 00:00:00' WHERE team_name='Synthetic Team 2'");
            controller.cancel(Map.of("eventId", 2L), userRequest(1004));
            assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
            assertThat(controller.getSignupStatus(2L, userRequest(1003)).getData()).isEqualTo("pending");
            var info = controller.getMySignupDetail(2L, userRequest(1003)).getData();
            assertThat(info.getTeamName()).isEqualTo("Synthetic Team 1");
            assertThat(info.getSignupTime()).isEqualTo(LocalDateTime.of(2026, 1, 1, 0, 0));
            assertThat(controller.cancel(Map.of("eventId", 2L), userRequest(1003)).getCode()).isNotEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT status FROM signup_team WHERE team_name='Synthetic Team 1'", String.class)).isEqualTo("pending");
            results.add(Map.of("scenario", "active_team_preferred_over_newer_cancelled_history", "correctActiveSignupReturned", true));
        } finally {
            jdbc.update("UPDATE team_member SET member_id=1005 WHERE team_id=2 AND member_id=1003");
        }
    }

    private void sourceTeamIsOnlyProvenance() {
        reset();
        assertThat(attempt(controller, 2, 1001, 1L).kind).isEqualTo("success");
        LocalDateTime original = jdbc.queryForObject("SELECT signup_time FROM signup_team", LocalDateTime.class);
        long originalId = jdbc.queryForObject("SELECT signup_id FROM signup_team", Long.class);
        controller.cancel(Map.of("eventId", 2L), userRequest(1001));
        jdbc.update("UPDATE team SET team_name='Renamed Source Team' WHERE team_id=1");
        try {
            var registration = Map.<String,Object>of("eventId", 2L, "teamIds", List.of(1L), "teamType", "official");
            assertThat(schoolController.schoolAdminSignup(registration, schoolRequest()).getData()).containsEntry("success", 1);
            assertFirstSignup("signup_team", originalId, "pending", original);
            assertThat(jdbc.queryForObject("SELECT source_team_id FROM signup_team", Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT team_name FROM signup_team", String.class)).isEqualTo("Renamed Source Team");
            controller.cancel(Map.of("eventId", 2L), userRequest(1001));
            jdbc.update("UPDATE team SET team_name='Imported Renamed Team' WHERE team_id=1");
            assertThat(controller.batchImport(Map.of("eventId", 2L, "content", "Imported Renamed Team\tofficial")).getData()).containsEntry("success", 1);
            assertFirstSignup("signup_team", originalId, "approved", original);
            jdbc.update("UPDATE event SET is_team=1,min_member=3,max_member=3 WHERE event_id=3");
            assertThat(attempt(controller, 3, 1001, 1L).kind).isEqualTo("success");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team WHERE source_team_id=1", Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(DISTINCT event_id) FROM signup_team WHERE source_team_id=1", Integer.class)).isEqualTo(2);
            // No foreign key to the source team: historical snapshots survive its deletion.
            jdbc.update("DELETE FROM team_member WHERE team_id=1");
            jdbc.update("DELETE FROM team WHERE team_id=1");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team WHERE source_team_id=1", Integer.class)).isEqualTo(2);
            results.add(Map.of("scenario", "source_team_id_is_provenance_only", "renamePreservedIdentityAndTime", true,
                    "sameTeamCanRegisterDifferentEvents", true, "sourceDeletionKeepsSnapshots", true));
        } finally {
            jdbc.update("UPDATE event SET is_team=0,min_member=1,max_member=1 WHERE event_id=3");
            jdbc.update("INSERT INTO team(team_id,team_name,leader_id) VALUES(1,'Synthetic Team 1',1001) ON CONFLICT(team_id) DO UPDATE SET team_name='Synthetic Team 1'");
            jdbc.update("DELETE FROM team_member WHERE team_id=1");
            jdbc.update("INSERT INTO team_member(team_id,member_id,status) VALUES(1,1002,'1'),(1,1003,'1')");
        }
    }

    private void seedCredentials(boolean team, long signupId) {
        String table = team ? "signup_team" : "signup_personal";
        jdbc.update("UPDATE " + table + " SET contest_account='synthetic-revocation',contest_password='synthetic-secret',seat_number='synthetic-seat' WHERE signup_id=?", signupId);
        if (team) jdbc.update("UPDATE signup_team_detail SET contest_account='member-'||user_id,contest_password='synthetic-member-secret',seat_number='member-seat-'||user_id WHERE signup_team_id=?", signupId);
    }

    private void assertCredentialsCleared(boolean team, long signupId) {
        String table = team ? "signup_team" : "signup_personal";
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE signup_id=? AND (contest_account IS NOT NULL OR contest_password IS NOT NULL OR seat_number IS NOT NULL)", Integer.class, signupId)).isZero();
        if (team) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail WHERE signup_team_id=? AND (contest_account IS NOT NULL OR contest_password IS NOT NULL OR seat_number IS NOT NULL)", Integer.class, signupId)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail WHERE signup_team_id=?", Integer.class, signupId)).isEqualTo(3);
        }
    }

    private void credentialRevocationAcrossEntryPoints() {
        for (boolean team : List.of(false, true)) {
            reset();
            long eventId = team ? 2 : 1;
            long userId = team ? 1001 : 1;
            String table = team ? "signup_team" : "signup_personal";
            assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
            long id = jdbc.queryForObject("SELECT signup_id FROM " + table, Long.class);
            LocalDateTime first = jdbc.queryForObject("SELECT signup_time FROM " + table, LocalDateTime.class);
            String content = team ? "Synthetic Team 1\t\t\tsynthetic-reimport\tsynthetic-secret\tA1"
                    : "Synthetic University\tsynthetic-1\tsynthetic-reimport\tsynthetic-secret\tA1";
            for (String status : List.of("rejected", "cancelled")) {
                seedCredentials(team, id);
                assertThat(controller.batchUpdateStatus(Map.of("eventId", eventId, "status", status, "signupIds", List.of(id))).getCode()).isEqualTo(200);
                assertCredentialsCleared(team, id);
                assertFirstSignup(table, id, status, first);
                for (boolean preview : List.of(true, false)) {
                    assertThat(controller.importCredentials(Map.of("eventId", eventId, "content", content, "preview", preview)).getData())
                            .containsEntry("success", 0).containsEntry("failure", 1);
                }
                assertCredentialsCleared(team, id);
                // Repeating the same inactive status also cleans older bad data.
                seedCredentials(team, id);
                controller.batchUpdateStatus(Map.of("eventId", eventId, "status", status, "signupIds", List.of(id)));
                assertCredentialsCleared(team, id);
                assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
                assertCredentialsCleared(team, id);
            }
            seedCredentials(team, id);
            assertThat(controller.cancel(Map.of("eventId", eventId), userRequest(userId)).getCode()).isEqualTo(200);
            assertCredentialsCleared(team, id);
            assertFirstSignup(table, id, "cancelled", first);
            assertThat(attempt(controller, eventId, userId, team ? 1L : null).kind).isEqualTo("success");
            seedCredentials(team, id);
            assertThat(schoolController.cancelSchoolSignups(Map.of("eventId", eventId, "signupIds", List.of(id)), schoolRequest()).getCode()).isEqualTo(200);
            assertCredentialsCleared(team, id);
            assertFirstSignup(table, id, "cancelled", first);
            assertThat(schoolController.reapplySchoolSignups(Map.of("eventId", eventId, "signupIds", List.of(id)), schoolRequest()).getData()).containsEntry("success", 1);
            assertCredentialsCleared(team, id);
            assertFirstSignup(table, id, "pending", first);
            assertThat(controller.importCredentials(Map.of("eventId", eventId, "content", content)).getData()).containsEntry("success", 1);
            assertThat(jdbc.queryForObject("SELECT contest_account FROM " + table + " WHERE signup_id=?", String.class, id)).isEqualTo("synthetic-reimport");
            results.add(Map.of("scenario", team ? "team_inactive_credentials_revoked" : "personal_inactive_credentials_revoked",
                    "selfCancel", true, "adminRejectAndCancel", true, "schoolCancel", true,
                    "memberCredentialsAlsoCleared", true, "inactiveImportsRejected", true, "firstSignupTimePreserved", true));
        }
    }

    private void failedSchoolCancelPreservesCredentials() {
        for (boolean team : List.of(false, true)) {
            reset();
            long eventId = team ? 2 : 1;
            String table = team ? "signup_team" : "signup_personal";
            assertThat(attempt(controller, eventId, team ? 1001 : 1, team ? 1L : null).kind).isEqualTo("success");
            assertThat(attempt(controller, eventId, team ? 1004 : 2, team ? 2L : null).kind).isEqualTo("success");
            var ids = jdbc.queryForList("SELECT signup_id FROM " + table + " ORDER BY signup_id", Long.class);
            seedCredentials(team, ids.get(0));
            long otherSchoolUser = team ? 1004 : 2;
            jdbc.update("UPDATE users SET major_id=NULL WHERE user_id=?", otherSchoolUser);
            try {
                var result = schoolController.cancelSchoolSignups(Map.of("eventId", eventId, "signupIds", ids), schoolRequest());
                assertThat(result.getCode()).isNotEqualTo(200);
                assertThat(jdbc.queryForObject("SELECT status FROM " + table + " WHERE signup_id=?", String.class, ids.get(0))).isEqualTo("pending");
                assertThat(jdbc.queryForObject("SELECT contest_account FROM " + table + " WHERE signup_id=?", String.class, ids.get(0))).isEqualTo("synthetic-revocation");
                assertThat(jdbc.queryForObject("SELECT contest_password FROM " + table + " WHERE signup_id=?", String.class, ids.get(0))).isEqualTo("synthetic-secret");
                assertThat(jdbc.queryForObject("SELECT seat_number FROM " + table + " WHERE signup_id=?", String.class, ids.get(0))).isEqualTo("synthetic-seat");
                if (team) assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail WHERE signup_team_id=? AND contest_password='synthetic-member-secret'", Integer.class, ids.get(0))).isEqualTo(3);
            } finally {
                jdbc.update("UPDATE users SET major_id=1 WHERE user_id=?", otherSchoolUser);
            }
        }
        results.add(Map.of("scenario", "failed_school_cancel_preserves_credentials", "wholeBatchAuthorizedBeforeRevocation", true));
    }

    private void inactiveCredentialMigration() throws IOException {
        reset();
        LocalDateTime first = LocalDateTime.of(2026, 1, 1, 0, 0);
        for (String status : List.of("pending", "approved", "rejected", "cancelled")) {
            jdbc.update("INSERT INTO signup_personal(event_id,user_id,status,signup_time,contest_account,contest_password,seat_number) VALUES(1,?,?,?,?,?,?)",
                    100L + List.of("pending", "approved", "rejected", "cancelled").indexOf(status), status, first, "personal-"+status, "synthetic-secret", "synthetic-seat");
            jdbc.update("INSERT INTO signup_team(event_id,team_name,status,signup_time,contest_account,contest_password,seat_number) VALUES(2,?,?,?,?,?,?)",
                    "Migration-"+status, status, first, "team-"+status, "synthetic-secret", "synthetic-seat");
            long teamId = jdbc.queryForObject("SELECT signup_id FROM signup_team WHERE team_name=?", Long.class, "Migration-"+status);
            jdbc.update("INSERT INTO signup_team_detail(signup_team_id,user_id,member_order,contest_account,contest_password,seat_number) VALUES(?,1001,0,?,?,?)", teamId, "member-"+status, "synthetic-secret", "synthetic-seat");
        }
        String sql = Files.readString(Path.of("../SQL/migration_signup_inactive_credentials.sql"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        for (String table : List.of("signup_personal", "signup_team")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE status IN ('rejected','cancelled') AND (contest_account IS NOT NULL OR contest_password IS NOT NULL OR seat_number IS NOT NULL)", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE status IN ('pending','approved') AND contest_account IS NOT NULL AND contest_password IS NOT NULL AND seat_number IS NOT NULL", Integer.class)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE signup_time=?", Integer.class, first)).isEqualTo(4);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail d JOIN signup_team s ON s.signup_id=d.signup_team_id WHERE s.status IN ('rejected','cancelled') AND (d.contest_account IS NOT NULL OR d.contest_password IS NOT NULL OR d.seat_number IS NOT NULL)", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_team_detail d JOIN signup_team s ON s.signup_id=d.signup_team_id WHERE s.status IN ('pending','approved') AND d.contest_account IS NOT NULL AND d.contest_password IS NOT NULL AND d.seat_number IS NOT NULL", Integer.class)).isEqualTo(2);
        results.add(Map.of("scenario", "inactive_credential_migration", "rerunnable", true,
                "inactivePersonalTeamAndMembersCleared", true, "activeCredentialsPreserved", true, "timestampsPreserved", true));
    }

    private void useIndependentReplicaGuard() throws Exception {
        // Simulate another process: its local queue/permits must not be shared with A.
        var original = (org.springframework.aop.framework.Advised) replica;
        var factory = new org.springframework.aop.framework.ProxyFactory(original.getTargetSource().getTarget());
        factory.setProxyTargetClass(true);
        factory.addAdvisor(new SignupWriteAdmissionConfig().signupWriteAdmissionAdvisor(pool));
        for (var advisor : original.getAdvisors()) {
            if (advisor instanceof org.springframework.transaction.interceptor.BeanFactoryTransactionAttributeSourceAdvisor) factory.addAdvisor(advisor);
        }
        replica = (EventController) factory.getProxy();
    }

    private void admissionPreservesSharedConnections() throws Exception {
        reset();
        jdbc.execute("INSERT INTO event(event_id,name,type,is_team,signup_start,signup_end,max_signup,status) SELECT 100+i,'Synthetic queue '||i,'XCPC',0,now()-interval '1 day',now()+interval '1 day',100000,1 FROM generate_series(0,29) i");
        var entered = new CountDownLatch(15);
        var release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(30);
        var requests = new ArrayList<Future<Outcome>>();
        transactions.everyCommit.set(() -> { entered.countDown(); await(release); });
        try {
            for (int i=0;i<30;i++) {
                final long event=100+i;
                requests.add(workers.submit(() -> attempt(controller,event,1,null)));
            }
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            Thread.sleep(100);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(15);
            long started=System.nanoTime();
            assertThat(jdbc.queryForObject("SELECT 1",Integer.class)).isEqualTo(1);
            double latency=elapsed(started);
            assertThat(latency).isLessThan(1000);
            release.countDown();
            for (var request:requests) assertThat(request.get(5,TimeUnit.SECONDS).kind).isEqualTo("success");
            results.add(Map.of("scenario","many_contests_leave_shared_connections_available","concurrentWrites",30,
                    "maximumAdmittedWrites",15,"sharedPoolSize",30,"unrelatedQueryMs",round(latency)));
        } finally {
            release.countDown(); transactions.everyCommit.set(null);
            workers.shutdownNow(); workers.awaitTermination(5,TimeUnit.SECONDS);
            reset(); jdbc.execute("DELETE FROM event WHERE event_id BETWEEN 100 AND 129");
        }
    }

    private void enqueueAuditNotice(String address, String name, String status, long userId) {
        Long id = jdbc.queryForObject("INSERT INTO signup_personal(event_id,user_id,status) VALUES(1,?,?) RETURNING signup_id", Long.class, userId, status);
        notifications.enqueue(1L, "personal", id, Map.of(address, "Synthetic"), name, null, status, null);
    }

    private void notificationReliability() throws Exception {
        reset();var tx=new TransactionTemplate(transactions);clearInvocations(email);
        assertThatThrownBy(()->tx.execute(status->{
            enqueueAuditNotice("rollback@example.invalid", "Rollback", "pending", 9000);
            throw new IllegalStateException("synthetic rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_signup_notification",Integer.class)).isZero();
        tx.executeWithoutResult(status->enqueueAuditNotice("retry@example.invalid", "Retry", "pending", 9001));
        doThrow(new IllegalStateException("synthetic SMTP outage")).doNothing().when(email)
                .sendEventSignupStatusToRecipient(eq("retry@example.invalid"),anyString(),anyString(),nullable(String.class),anyString(),nullable(String.class));
        assertThat(notificationTask.deliverOne()).isTrue();
        assertThat(jdbc.queryForObject("SELECT attempts FROM event_signup_notification",Integer.class)).isEqualTo(1);
        assertThat(notificationTask.deliverOne()).isFalse();
        jdbc.update("UPDATE event_signup_notification SET available_at=now()-interval '1 second'");
        assertThat(notificationTask.deliverOne()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_signup_notification",Integer.class)).isZero();
        verify(email,times(2)).sendEventSignupStatusToRecipient(eq("retry@example.invalid"),anyString(),anyString(),nullable(String.class),anyString(),nullable(String.class));
        // While the first transaction is uncommitted, a worker cannot observe its message.
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var worker=Executors.newSingleThreadExecutor();
        transactions.firstCommit.set(()->{entered.countDown();await(release);});
        try {
            var first=worker.submit(()->attempt(controller,1,1,null));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(notificationTask.deliverOne()).isFalse();release.countDown();assertThat(first.get(5,TimeUnit.SECONDS).kind).isEqualTo("success");
            assertThat(notificationTask.deliverOne()).isTrue();
        } finally {release.countDown();transactions.firstCommit.set(null);worker.shutdownNow();}
        results.add(Map.of("scenario","notification_transaction_and_retry","rollbackRemovedTask",true,"retryRecovered",true,"sentOnlyAfterCommit",true));
    }

    private void slowNotificationDoesNotBlockSignup() throws Exception {
        reset();assertThat(attempt(controller,1,1,null).kind).isEqualTo("success");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        doAnswer(call->{entered.countDown();await(release);return null;}).when(email)
                .sendEventSignupStatusToRecipient(eq("audit-1@example.invalid"),anyString(),anyString(),nullable(String.class),anyString(),nullable(String.class));
        try {
            var sending=workers.submit(notificationTask::deliverOne);assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var signup=workers.submit(()->attempt(controller,1,2,null));
            assertThat(signup.get(2,TimeUnit.SECONDS).kind).isEqualTo("success");
            assertThat(sending.isDone()).isFalse();
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            release.countDown();assertThat(sending.get(5,TimeUnit.SECONDS)).isTrue();
            results.add(Map.of("scenario","blocked_smtp_does_not_hold_signup_or_db_connection","signupCompletedWhileSmtpBlocked",true,"activeConnectionsDuringBlockedSmtp",0));
        } finally {release.countDown();workers.shutdownNow();}
    }

    private void parallelNotificationDelivery() throws Exception {
        reset();var tx=new TransactionTemplate(transactions);
        Map<String,List<String>> sent=new ConcurrentHashMap<>();
        doAnswer(call->{
            sent.computeIfAbsent(call.getArgument(0),key->Collections.synchronizedList(new ArrayList<>())).add(call.getArgument(4));
            Thread.sleep(5);return null;
        }).when(email).sendEventSignupStatusToRecipient(startsWith("claim-"),anyString(),anyString(),nullable(String.class),anyString(),nullable(String.class));
        tx.executeWithoutResult(status->{
            for(int i=0;i<20;i++) {
                enqueueAuditNotice("claim-"+i+"@example.invalid", "Parallel", "pending", 9000+i);
                enqueueAuditNotice("claim-"+i+"@example.invalid", "Parallel", "approved", 9500+i);
            }
        });
        var secondWorker=new EventSignupNotificationTask(jdbc,email);
        var workers=Executors.newFixedThreadPool(4);var futures=new ArrayList<Future<?>>();
        try {
            for(int i=0;i<4;i++) {
                final EventSignupNotificationTask task=i%2==0?notificationTask:secondWorker;
                futures.add(workers.submit(()->{while(task.deliverOne()) { }}));
            }
            for(var future:futures)future.get(5,TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM event_signup_notification",Integer.class)).isZero();
            assertThat(sent).hasSize(20);
            sent.values().forEach(statuses->assertThat(statuses).containsExactly("pending","approved"));
            // Recover a task claimed by a worker that stopped before delivery.
            tx.executeWithoutResult(status->enqueueAuditNotice("claim-recover@example.invalid", "Recovery", "pending", 9900));
            jdbc.update("UPDATE event_signup_notification SET attempts=1,available_at=now()+interval '5 minutes'");
            assertThat(secondWorker.deliverOne()).isFalse();
            jdbc.update("UPDATE event_signup_notification SET available_at=now()-interval '1 second'");
            assertThat(secondWorker.deliverOne()).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM event_signup_notification",Integer.class)).isZero();
            results.add(Map.of("scenario","notification_parallel_delivery_and_lease_recovery","recipients",20,"messages",40,"recipientOrderPreserved",true,"expiredLeaseRecovered",true));
        } finally {workers.shutdownNow();secondWorker.destroy();}
    }

    private void awaitDeliveryIdle() throws Exception {
        var workers=(ThreadPoolExecutor)org.springframework.test.util.ReflectionTestUtils.getField(notificationTask,"workers");
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(workers.getActiveCount()>0&&System.nanoTime()<deadline)Thread.sleep(10);
        assertThat(workers.getActiveCount()).isZero();
    }

    private void queryPlans() {
        reset();
        jdbc.execute("INSERT INTO signup_team(event_id,team_name,status) SELECT 2,'Historical '||i,'approved' FROM generate_series(1,10000) i");
        jdbc.execute("INSERT INTO signup_team_detail(signup_team_id,user_id,member_order) SELECT signup_id,5000+signup_id%5000,0 FROM signup_team");
        jdbc.execute("ANALYZE signup_team; ANALYZE signup_team_detail");
        var plan=jdbc.queryForList("EXPLAIN (ANALYZE,BUFFERS) SELECT COUNT(*) FROM signup_team s JOIN signup_team_detail d ON s.signup_id=d.signup_team_id WHERE s.event_id=2 AND d.user_id=123 AND s.status IN ('approved','pending')",String.class);
        jdbc.execute("DROP INDEX idx_std_user");
        var without=jdbc.queryForList("EXPLAIN (ANALYZE,BUFFERS) SELECT COUNT(*) FROM signup_team s JOIN signup_team_detail d ON s.signup_id=d.signup_team_id WHERE s.event_id=2 AND d.user_id=123 AND s.status IN ('approved','pending')",String.class);
        results.add(Map.of("scenario","membership_query_10000_teams_one_member_each","withUserIndex",plan,"withoutUserIndex",without));
    }
    private static void await(CountDownLatch latch) {try{if(!latch.await(8,TimeUnit.SECONDS))throw new IllegalStateException("Audit latch timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    private static double elapsed(long start){return (System.nanoTime()-start)/1e6;}
    private static double round(double value){return Math.round(value*100.0)/100.0;}
    private static double percentile(double[] values,double p){return round(values[Math.max(0,(int)Math.ceil(values.length*p)-1)]);}
    private record Outcome(double ms,String kind,String detail){}

    @Intercepts({@Signature(type=Executor.class,method="update",args={MappedStatement.class,Object.class}),@Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class})})
    public static class QueryCounter implements Interceptor {
        final AtomicLong count=new AtomicLong();
        @Override public Object intercept(Invocation invocation)throws Throwable{count.incrementAndGet();return invocation.proceed();}
    }
    public static class AuditTransactions extends DataSourceTransactionManager {
        final AtomicReference<Runnable> firstCommit=new AtomicReference<>();
        final AtomicReference<Runnable> everyCommit=new AtomicReference<>();
        AuditTransactions(DataSource source){super(source);}
        @Override protected void doCommit(DefaultTransactionStatus status){Runnable hook=firstCommit.getAndSet(null);if(hook!=null)hook.run();Runnable all=everyCommit.get();if(all!=null)all.run();super.doCommit(status);}
    }
    @Configuration
    @Import({EventSignupPolicy.class, EventSignupNotificationTask.class, SignupTeamIdentityService.class, SignupCredentialService.class, ExternalBoardService.class, SignupWriteAdmissionConfig.class, AdmissionTicketDownloads.class, SchoolAdminScope.class})
    @EnableTransactionManagement(proxyTargetClass=true) @MapperScan("com.cwnupaa.backend.mapper")
    static class Config {
        // The audit inspects committed queue rows before triggering delivery explicitly.
        @Bean EventSignupNotificationService signupNotifications(JdbcTemplate jdbc) {
            return new EventSignupNotificationService(jdbc, event -> {});
        }

        @Bean com.cwnupaa.backend.service.BoardAdmissionTicketService boardTickets() {
            return org.mockito.Mockito.mock(com.cwnupaa.backend.service.BoardAdmissionTicketService.class);
        }

        @Bean HikariDataSource dataSource(){
            String url=System.getenv("SIGNUP_AUDIT_JDBC_URL");
            if(url==null||!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/signup_audit"))throw new IllegalArgumentException("Only an isolated local signup_audit database is allowed");
            var pool=new HikariDataSource();pool.setJdbcUrl(url);pool.setUsername("postgres");pool.setPassword("signup-audit-test");pool.setMaximumPoolSize(30);pool.setMinimumIdle(5);pool.setConnectionTimeout(3000);return pool;
        }
        @Bean QueryCounter queryCounter(){return new QueryCounter();}
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source,QueryCounter counter)throws Exception{var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);factory.setPlugins(counter);return factory.getObject();}
        @Bean JdbcTemplate jdbcTemplate(DataSource source){return new JdbcTemplate(source);}
        @Bean AuditTransactions transactionManager(DataSource source){return new AuditTransactions(source);}
        @Bean EventController controllerA(){return new EventController();}
        @Bean EventController controllerB(){return new EventController();}
        @Bean SchoolSignupAdminController schoolController(){return new SchoolSignupAdminController();}
    }
}
