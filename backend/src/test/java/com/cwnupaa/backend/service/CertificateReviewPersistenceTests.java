package com.cwnupaa.backend.service;

import com.cwnupaa.backend.dto.IdentityReviewConfigDTO;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Uses a random schema in an explicitly supplied loopback-only disposable PostgreSQL database. */
@EnabledIfSystemProperty(named = "certificate.test.jdbc", matches = ".+")
class CertificateReviewPersistenceTests {
    private static final String TITLE = "第十七届算法测试赛";
    private static final String HASH = "a".repeat(64);
    private final CertificateEvidenceReviewer reviewer = mock(CertificateEvidenceReviewer.class);
    private final FileSystemMapper files = mock(FileSystemMapper.class);
    private final SystemConfigService config = mock(SystemConfigService.class);
    private final AtomicBoolean enabled = new AtomicBoolean(true);
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private CertificateReviewService reviews;
    private CertificateDuplicateCheck duplicates;
    private String schema;

    @BeforeEach
    void createFixture() throws Exception {
        String url = System.getProperty("certificate.test.jdbc");
        assertThat(url).matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1):[0-9]+/[a-zA-Z_][a-zA-Z0-9_]*");
        String user = System.getProperty("certificate.test.user", "postgres");
        String pass = System.getProperty("certificate.test.password", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, user, pass));
        schema = "cert_review_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE SCHEMA " + schema);
        var ds = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, pass);
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
            CREATE TABLE university (university_id bigint primary key, university_name text);
            CREATE TABLE school (school_id bigint primary key, university_id bigint);
            CREATE TABLE major (major_id bigint primary key, school_id bigint);
            CREATE TABLE users (user_id bigint primary key, number_id text, real_name text, major_id bigint);
            CREATE TABLE contest_category (category_id bigint primary key, name text);
            CREATE TABLE term (term_id bigint primary key, start_time timestamp, end_time timestamp);
            CREATE TABLE certificate_level (level_id bigint primary key, level_type text, rank_type text);
            CREATE TABLE certificate_verify (certificate_verify_id bigint primary key, user_id bigint, event_name text,
                status text, file_id bigint, is_team integer, category_id bigint, level_id bigint, term bigint, time timestamp,
                sub_project_name text, advisor text, comments text, audit_user_id bigint, replay_time timestamp);
            CREATE TABLE certificate_member (member_id bigserial primary key, certificate_verify_id bigint, user_id bigint,
                student_id text, name text, school_name text, sort_order int);
            CREATE TABLE certificate_type (certificate_type_id bigint primary key, type_name text, type_id bigint,
                level_scope text, is_team int, time timestamp);
            CREATE TABLE certificate_issue (issue_id bigint primary key, certificate_type_id bigint, level_scope text,
                award_name text, issue_date date, certificate_kind int, status text, custom_fields text);
            CREATE TABLE certificate_issue_member (issue_id bigint, user_id bigint, student_id text, member_name text, school_name text);
            CREATE TABLE certificate_grant (certificate_download_id bigint primary key, issue_id bigint, certificate_type_id bigint,
                user_id bigint, user_account text, real_name text, school_name text, group_id text);
            INSERT INTO university VALUES (1,'示例大学');
            INSERT INTO users VALUES (11,'0011','陈安'),(12,'0012','李文青'),(13,'0013','林星');
            INSERT INTO contest_category VALUES (1,'算法测试赛');
            INSERT INTO certificate_level VALUES (1,'省级','一等奖');
            INSERT INTO term VALUES (1,'2026-02-01','2026-07-10');
            """);
        Path migration = Path.of("../SQL/migration_certificate_ai_review.sql");
        if (!Files.exists(migration)) migration = Path.of("SQL/migration_certificate_ai_review.sql");
        try (var connection = ds.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(migration));
        }
        when(config.getIdentityReviewConfig()).thenAnswer(i -> {
            var value = new IdentityReviewConfigDTO();
            value.setCertificateEnabled(enabled.get());
            return value;
        });
        duplicates = new CertificateDuplicateCheck(jdbc);
        reviews = new CertificateReviewService(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)),
                duplicates, reviewer, files, mock(UserMapper.class), mock(EmailService.class), config);
    }

    @AfterEach
    void dropFixture() {
        if (admin != null && schema != null) admin.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    private void submit(int id, long owner, String title, boolean team) {
        long fileId = 400L + id;
        jdbc.update("""
            INSERT INTO certificate_verify(certificate_verify_id,user_id,event_name,status,file_id,is_team,category_id,level_id,term,time)
            VALUES(?,?,?,'pending',?,?,1,1,1,'2026-05-08')
            """, id, owner, title, fileId, team ? 1 : 0);
        var file = new FileSystem();
        file.setFileId(fileId);
        file.setUploaderId(owner);
        file.setAccessPurpose("CERTIFICATE");
        when(files.selectById(fileId)).thenReturn(file);
        reviews.queue(id);
    }

    private void member(int application, long user, int order) {
        jdbc.update("""
            INSERT INTO certificate_member(certificate_verify_id,user_id,student_id,name,school_name,sort_order)
            SELECT ?,user_id,number_id,real_name,'示例大学',? FROM users WHERE user_id=?
            """, application, order, user);
    }

    private String status(int id) {
        return jdbc.queryForObject("SELECT status FROM certificate_verify WHERE certificate_verify_id=?", String.class, id);
    }

    private String ai(int id) {
        return jdbc.queryForObject("SELECT ai_review_status FROM certificate_verify WHERE certificate_verify_id=?", String.class,id);
    }

    private CertificateEvidenceReviewer.Review match() {
        return new CertificateEvidenceReviewer.Review(CertificateEvidenceReviewer.Outcome.MATCH, "全部相符", HASH, TITLE);
    }

    @Test
    void teamMembersCannotResubmitTheSameAwardFromDifferentAccountsOrNewUploads() {
        submit(1, 11, TITLE, true);
        member(1, 11, 0);
        member(1, 12, 1);
        submit(2, 12, "重新命名的照片", true);
        member(2, 12, 0);
        member(2, 11, 1);
        when(reviewer.review(any(), any())).thenAnswer(invocation -> {
            var claim = invocation.getArgument(0, CertificateEvidenceReviewer.Claim.class);
            assertThat(claim.members()).containsExactlyInAnyOrder("陈安","李文青");
            assertThat(claim.termEnd()).isEqualTo(LocalDate.parse("2026-07-10"));
            return match();
        });
        assertThat(reviews.reviewNext()).isTrue();
        assertThat(reviews.reviewNext()).isTrue();
        assertThat(status(1)).isEqualTo("approved");
        assertThat(status(2)).isEqualTo("rejected");
        assertThat(duplicates.check(2).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
        assertThat(reviews.reviewNext()).isFalse();
    }

    @Test
    void recognizesCurrentOfficialAndLegacyOfficialAwards() {
        submit(1, 11, TITLE, false);
        submit(2, 12, TITLE, false);
        jdbc.update("INSERT INTO certificate_type VALUES (1,?,1,'省级',0,'2026-05-08')", TITLE);
        jdbc.update("INSERT INTO certificate_issue VALUES (100,1,'省级','一等奖','2026-05-08',0,'active')");
        jdbc.update("INSERT INTO certificate_issue_member VALUES (100,11,'0011','陈安','示例大学')");
        jdbc.update("INSERT INTO certificate_grant VALUES (200,NULL,1,NULL,'0012','李文青','示例大学')");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
        assertThat(duplicates.check(1).details()).contains("官方发放");
        assertThat(duplicates.check(2).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
        assertThat(duplicates.check(2).details()).contains("历史发放");
        assertThat(reviews.manualDecision(2,true,"已核对",9L,true,false).getCode()).isEqualTo(409);
        assertThat(status(2)).isEqualTo("pending");
    }

    @Test
    void unboundHistoricalGrantsCannotMatchStudentsAtDifferentSchools() {
        submit(1, 11, TITLE, false);
        member(1, 11, 0);
        jdbc.update("INSERT INTO certificate_type VALUES (1,?,1,'省级',0,'2026-05-08')", TITLE);
        jdbc.update("INSERT INTO certificate_grant VALUES (200,NULL,1,NULL,'0011','陈安','其他大学')");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.DISTINCT);

        // The same unbound record becomes an exact match once its school is corrected.
        jdbc.update("UPDATE certificate_grant SET school_name='示例大学' WHERE certificate_download_id=200");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
    }

    @Test
    void officialTeamGrantMatchesBothMembersWithAbbreviatedEventAndNoSnapshot() {
        submit(1, 12, "第17届蓝桥杯", true);
        member(1,12,0);
        member(1,11,1);
        String title="第十七届蓝桥杯全国软件和信息技术专业人才大赛";
        jdbc.update("INSERT INTO certificate_type VALUES (1,?,1,'省级',1,'2026-05-08')",title);
        jdbc.update("INSERT INTO certificate_issue VALUES (100,1,'省级','省级一等奖','2026-05-01',1,'active')");
        jdbc.update("INSERT INTO certificate_grant VALUES (200,100,1,NULL,'0011','陈安','示例大学'),(201,100,1,NULL,'0012','李文青','示例大学')");
        when(reviewer.review(any(),any())).thenReturn(new CertificateEvidenceReviewer.Review(
                CertificateEvidenceReviewer.Outcome.MATCH,"信息相符",HASH,title));
        assertThat(reviews.reviewNext()).isTrue();
        assertThat(status(1)).isEqualTo("rejected");
        assertThat(duplicates.check(1).details()).contains("官方发放");
        assertThat(jdbc.queryForObject("SELECT ai_review_reason FROM certificate_verify WHERE certificate_verify_id=1",String.class)).contains("官方发放 #100");
        jdbc.update("UPDATE certificate_issue SET status='revoked' WHERE issue_id=100");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.DISTINCT);
    }

    @Test
    void legacyTeamMatchesItsCompleteRosterWithoutBorrowingMembersFromOtherCertificates() {
        submit(1,12,TITLE,true);
        member(1,12,0);
        member(1,11,1);
        jdbc.update("INSERT INTO certificate_type VALUES (1,?,1,'省级',1,'2026-05-08'), (2,'另一奖项',1,'省级',1,'2025-05-08')",TITLE);
        jdbc.update("""
                INSERT INTO certificate_grant VALUES
                (200,NULL,1,11,NULL,NULL,'示例大学','team'),
                (201,NULL,1,NULL,'0012','李文青','示例大学','team'),
                (202,NULL,2,NULL,'0013','林星','示例大学','team')
                """);
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
        jdbc.update("UPDATE certificate_grant SET school_name='其他大学' WHERE certificate_download_id=201");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.POSSIBLE);
    }

    @Test
    void explicitOfficialTracksAreComparedAndAnUnusedTemplateAddsNoAward() {
        submit(1,11,TITLE,false);
        jdbc.update("UPDATE certificate_verify SET sub_project_name='Java B组'");
        jdbc.update("INSERT INTO certificate_type VALUES (1,?,1,'省级',0,'2026-05-08')",TITLE);
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.DISTINCT);
        jdbc.update("INSERT INTO certificate_issue VALUES (100,1,'省级','一等奖','2026-05-08',0,'active',?)","{\"赛道\":\"Java B组\"}");
        jdbc.update("INSERT INTO certificate_issue_member VALUES (100,11,'0011','陈安','示例大学')");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.SAME);
        jdbc.update("UPDATE certificate_verify SET sub_project_name='Java A组'");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.DISTINCT);
        jdbc.update("UPDATE certificate_verify SET sub_project_name=NULL");
        assertThat(duplicates.check(1).match()).isEqualTo(CertificateDuplicateCheck.Match.POSSIBLE);
    }

    @Test
    void concurrentApprovalsCanApproveOnlyOneCopyOfAnAward() throws Exception {
        submit(1, 11, TITLE, false);
        submit(2, 11, TITLE, false);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> { start.await(); return reviews.manualDecision(1,true,"确认",9L,true,false).getCode(); });
            var second = pool.submit(() -> { start.await(); return reviews.manualDecision(2,true,"确认",8L,true,false).getCode(); });
            start.countDown();
            assertThat(List.of(first.get(6,TimeUnit.SECONDS),second.get(6,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
            assertThat(List.of(status(1),status(2))).containsExactlyInAnyOrder("approved","pending");
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void twoWorkersClaimDifferentRowsAndSerializeTheirFinalDuplicateCheck() throws Exception {
        submit(1, 11, TITLE, false);
        submit(2, 11, TITLE, false);
        var bothReading = new CountDownLatch(2);
        when(reviewer.review(any(), any())).thenAnswer(i -> {
            bothReading.countDown();
            assertThat(bothReading.await(6, TimeUnit.SECONDS)).isTrue();
            return match();
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(reviews::reviewNext);
            var second = pool.submit(reviews::reviewNext);
            assertThat(first.get(9, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(9, TimeUnit.SECONDS)).isTrue();
            assertThat(List.of(status(1),status(2))).containsExactlyInAnyOrder("approved","rejected");
            assertThat(reviews.reviewNext()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void staleAiResultCannotOverwriteTheManualDecision() throws Exception {
        submit(1,11,TITLE,false);
        var reading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(reviewer.review(any(), any())).thenAnswer(i -> {
            reading.countDown();
            assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
            return match();
        });
        var pool = Executors.newSingleThreadExecutor();
        try {
            var result = pool.submit(reviews::reviewNext);
            assertThat(reading.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(reviews.manualDecision(1,false,"人工核验驳回",9L,false,false).getCode()).isEqualTo(200);
            resume.countDown();
            assertThat(result.get(5,TimeUnit.SECONDS)).isTrue();
            assertThat(status(1)).isEqualTo("rejected");
            assertThat(jdbc.queryForObject("SELECT comments FROM certificate_verify WHERE certificate_verify_id=1",String.class))
                    .isEqualTo("人工核验驳回");
            assertThat(jdbc.queryForObject("SELECT ai_image_hash IS NULL FROM certificate_verify WHERE certificate_verify_id=1",
                    Boolean.class)).isTrue();
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void onlyExplicitRevocationCanReverseAnApprovedDecision() {
        submit(1, 11, TITLE, false);
        assertThat(reviews.manualDecision(1,true,"已审",9L,false,false).getCode()).isEqualTo(200);
        assertThat(reviews.manualDecision(1,false,"旧页面驳回",8L,false,false).getCode()).isEqualTo(409);
        assertThat(status(1)).isEqualTo("approved");
        assertThat(reviews.manualDecision(1,false,"核对原件后撤销",8L,false,true).getCode()).isEqualTo(200);
        assertThat(status(1)).isEqualTo("rejected");
        assertThat(reviews.manualDecision(1,true,"旧页面放行",9L,true,false).getCode()).isEqualTo(409);
    }

    @Test
    void disabledBeforeAndDuringRecognitionPreservesTheApplicationForLater() {
        submit(1,11,TITLE,false);
        enabled.set(false);
        assertThat(reviews.reviewNext()).isFalse();
        verifyNoInteractions(reviewer);
        enabled.set(true);
        when(reviewer.review(any(), any())).thenAnswer(i -> {
            enabled.set(false);
            return match();
        });
        assertThat(reviews.reviewNext()).isTrue();
        assertThat(status(1)).isEqualTo("pending");
        assertThat(ai(1)).isEqualTo("queued");
    }

    @Test
    void ambiguousOverlapRemainsPendingUntilAnAdministratorConfirmsTheAwardsAreDistinct() {
        submit(1, 11, TITLE, true);
        member(1, 11, 0);
        member(1, 12, 1);
        assertThat(reviews.manualDecision(1,true,"确认",9L,false,false).getCode()).isEqualTo(200);
        submit(2, 12, "算法测试赛另一个方向", true);
        member(2, 12, 0);
        member(2, 13, 1);
        when(reviewer.review(any(),any())).thenReturn(match());
        assertThat(reviews.reviewNext()).isTrue();
        assertThat(status(2)).isEqualTo("pending");
        assertThat(ai(2)).isEqualTo("manual");
        assertThat(duplicates.check(2).match()).isEqualTo(CertificateDuplicateCheck.Match.POSSIBLE);
        assertThat(reviews.manualDecision(2,true,"缺少确认",9L,false,false).getCode()).isEqualTo(409);
        assertThat(reviews.manualDecision(2,true,"已核对其他方向的获奖材料",9L,true,false).getCode()).isEqualTo(200);
        assertThat(status(2)).isEqualTo("approved");
    }
}
