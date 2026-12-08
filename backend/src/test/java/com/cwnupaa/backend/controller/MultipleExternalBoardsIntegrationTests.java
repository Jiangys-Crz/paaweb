package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.dto.ExternalBoardConfigDTO;
import com.cwnupaa.backend.dto.ResolverSettingsDTO;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.BoardBalloonService;
import com.cwnupaa.backend.service.ExternalBoardService;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService;
import com.cwnupaa.backend.service.ExternalBoardRosterService;
import com.cwnupaa.backend.service.ResolverPhotoService;
import com.cwnupaa.backend.service.ResolverEngineService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real SQL/transactions exercise the unchanged external HTTP payloads against distinct board IDs. */
@SpringJUnitConfig(MultipleExternalBoardsIntegrationTests.Config.class)
@MockBean({com.cwnupaa.backend.service.BoardReactionService.class, UserMapper.class, MajorMapper.class, SchoolMapper.class,
        UniversityMapper.class, ResolverPhotoService.class, ResolverEngineService.class})
class MultipleExternalBoardsIntegrationTests {
    private static final ZoneId CONTEST_ZONE = ZoneId.of("Asia/Shanghai");
    @Autowired private ExternalBoardService service;
    @Autowired private BoardBalloonService balloons;
    @Autowired private ExternalBoardController boards;
    @Autowired private ResolverPhotoService photos;
    @Autowired private ResolverEngineService resolverEngine;
    @Autowired private ExternalSubmitController external;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ExternalBoardRosterService roster;
    @Autowired private ExternalBoardAwardGroupService groups;
    @Autowired private EventMapper eventMapper;
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach void setup() {
        mvc = MockMvcBuilders.standaloneSetup(boards, external,
                new ExternalBoardRosterController(roster), new ExternalBoardAwardGroupController(groups)).build();
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
            CREATE TABLE event (
              event_id BIGINT PRIMARY KEY, category_id BIGINT, term_id BIGINT, name VARCHAR(200), type VARCHAR(50),
              is_team INTEGER, min_member INTEGER, max_member INTEGER, signup_start TIMESTAMP, signup_end TIMESTAMP,
              event_start TIMESTAMP, event_end TIMESTAMP, status INTEGER, max_signup INTEGER, description TEXT,
              is_external_open BOOLEAN, is_unfrozen BOOLEAN, admission_ticket_open BOOLEAN, admission_ticket_rules TEXT,
              actual_start_time TIMESTAMP, actual_end_time TIMESTAMP, freeze_time TIMESTAMP, medal_config TEXT)
            """);
        jdbc.execute("""
            CREATE TABLE external_board (
              board_id BIGINT GENERATED BY DEFAULT AS IDENTITY (START WITH 100) PRIMARY KEY,
              event_id BIGINT REFERENCES event(event_id), name VARCHAR(200), season VARCHAR(9) NOT NULL DEFAULT '2025-2026',
              type VARCHAR(50), is_team INTEGER, is_external_open BOOLEAN, score_precision SMALLINT,
              is_unfrozen BOOLEAN, actual_start_time TIMESTAMP, actual_end_time TIMESTAMP,
              freeze_time TIMESTAMP, medal_config TEXT, resolver_enabled BOOLEAN DEFAULT FALSE, resolver_password_hash TEXT,
              organization_display VARCHAR(16) DEFAULT 'school', resolver_single_step BOOLEAN DEFAULT TRUE,
              resolver_speed DOUBLE PRECISION DEFAULT 1.0, resolver_settings TEXT, practice_url VARCHAR(2048),
              UNIQUE(board_id,event_id))
            """);
        jdbc.execute("""
            CREATE TABLE term (term_id BIGINT PRIMARY KEY, term_name VARCHAR(40), start_time DATE, end_time DATE);
            INSERT INTO term VALUES (1,'2024-2025-2','2025-02-24','2025-07-12'),
                (2,'2025-2026-1','2025-09-08','2026-01-24'), (3,'2025-2026-2','2026-03-02','2026-07-18');
            """);
        jdbc.execute("""
            CREATE TABLE event_problem (
              relation_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
              event_id BIGINT, board_id BIGINT, display_id VARCHAR(10), problem VARCHAR(200), score INTEGER,
              time_limit INTEGER, memory_limit INTEGER, source_problem_id VARCHAR(200), source_color VARCHAR(7), active BOOLEAN NOT NULL DEFAULT TRUE,
              FOREIGN KEY(board_id,event_id) REFERENCES external_board(board_id,event_id) ON DELETE CASCADE)
            """);
        jdbc.execute("""
            CREATE TABLE external_board_balloon_color (
              board_id BIGINT, problem_relation_id BIGINT, color VARCHAR(7), PRIMARY KEY (board_id, problem_relation_id))
            """);
        jdbc.execute("""
            CREATE TABLE submit_record (
              submit_record_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
              event_id BIGINT, board_id BIGINT, user_id BIGINT, signup_team_id BIGINT, problem_id VARCHAR(50), problem_relation_id BIGINT,
              problem_name VARCHAR(200), language VARCHAR(20), code_content TEXT, code_length INTEGER,
              time_usage INTEGER, memory_usage INTEGER, rid VARCHAR(200), submit_time TIMESTAMP,
              result VARCHAR(20), score NUMERIC, raw_score NUMERIC, raw_max_score NUMERIC, UNIQUE(board_id,rid),
              external_participant_id BIGINT, external_member_id BIGINT,
              FOREIGN KEY(board_id,event_id) REFERENCES external_board(board_id,event_id) ON DELETE CASCADE)
            """);
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_award_groups.sql"))
                .execute(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        jdbc.execute("""
            CREATE TABLE external_board_participant (participant_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                board_id BIGINT REFERENCES external_board ON DELETE CASCADE, name VARCHAR(200), organization VARCHAR(200),
                UNIQUE(board_id, participant_id));
            CREATE TABLE external_board_participant_member (member_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                participant_id BIGINT REFERENCES external_board_participant ON DELETE CASCADE, contest_account VARCHAR(200),
                number_id VARCHAR(100), name VARCHAR(200), position INTEGER, UNIQUE(participant_id, member_id));
            ALTER TABLE submit_record ADD CONSTRAINT fk_submit_board_participant FOREIGN KEY(board_id, external_participant_id)
                REFERENCES external_board_participant(board_id, participant_id) ON DELETE CASCADE;
            ALTER TABLE submit_record ADD CONSTRAINT fk_submit_board_member FOREIGN KEY(external_participant_id, external_member_id)
                REFERENCES external_board_participant_member(participant_id, member_id) ON DELETE CASCADE;
            CREATE TABLE users (user_id BIGINT PRIMARY KEY, number_id VARCHAR(100), real_name VARCHAR(200),
                major_id BIGINT, user_name VARCHAR(50), email VARCHAR(100), phone VARCHAR(20));
            CREATE TABLE major (major_id BIGINT PRIMARY KEY, school_id BIGINT);
            CREATE TABLE school (school_id BIGINT PRIMARY KEY, university_id BIGINT, school_name VARCHAR(200));
            CREATE TABLE university (university_id BIGINT PRIMARY KEY, university_name VARCHAR(200));
            INSERT INTO university VALUES (1, '系统大学');
            INSERT INTO school VALUES (1, 1, '系统学院');
            INSERT INTO major VALUES (1, 1);
            """);
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_rating_staff.sql"))
                .execute(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_public_contest_accounts.sql"))
                .execute(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_roster_types.sql"))
                .execute(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        new ResourceDatabasePopulator(new FileSystemResource("../SQL/migration_external_board_roster_management.sql"))
                .execute(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        jdbc.execute("""
            CREATE TABLE signup_personal (
              signup_id BIGINT PRIMARY KEY, event_id BIGINT, user_id BIGINT, status VARCHAR(20), signup_time TIMESTAMP,
              is_ranking INTEGER, advisor VARCHAR(200), contest_account VARCHAR(50), contest_password VARCHAR(50),
              seat_number VARCHAR(50), type VARCHAR(50), created_by_user_id BIGINT, signup_source VARCHAR(50))
            """);
        jdbc.execute("""
            CREATE TABLE signup_team (
              signup_id BIGINT PRIMARY KEY, event_id BIGINT, source_team_id BIGINT, team_name VARCHAR(200), status VARCHAR(20), signup_time TIMESTAMP,
              is_ranking INTEGER, advisor VARCHAR(200), type VARCHAR(50), contest_account VARCHAR(50), contest_password VARCHAR(50),
              seat_number VARCHAR(50), created_by_user_id BIGINT, signup_source VARCHAR(50))
            """);
        jdbc.execute("""
            CREATE TABLE signup_team_detail (detail_id BIGINT PRIMARY KEY, signup_team_id BIGINT, user_id BIGINT,
              member_order INTEGER, contest_account VARCHAR(50), contest_password VARCHAR(50), seat_number VARCHAR(50))
            """);
        jdbc.execute("""
            CREATE TABLE external_board_admission_credential (
                board_id BIGINT, personal_signup_id BIGINT, team_signup_id BIGINT, team_detail_id BIGINT,
                contest_account VARCHAR(200), contest_password VARCHAR(255), seat_number VARCHAR(255))
            """);
        jdbc.execute("""
            CREATE TABLE external_app (app_id BIGINT PRIMARY KEY, app_name VARCHAR(100), app_key VARCHAR(100), status INTEGER,
              external_login_enabled BOOLEAN, external_board_enabled BOOLEAN, cp_tracker_read_enabled BOOLEAN DEFAULT FALSE,
              certificate_read_enabled BOOLEAN DEFAULT FALSE,
              create_time TIMESTAMP)
            """);
        jdbc.update("INSERT INTO event(event_id,name,type,is_team,event_start,event_end,status,is_external_open) VALUES(7,'比赛甲','XCPC',0,'2025-10-01 10:00:00','2025-10-01 15:00:00',1,false),(42,'比赛乙','XCPC',0,'2025-10-01 10:00:00','2025-10-01 15:00:00',1,false)");
        jdbc.update("INSERT INTO external_board(board_id,event_id,name,is_external_open,is_unfrozen,medal_config) VALUES(7,7,'历史榜',false,false,'{}')");
        jdbc.update("INSERT INTO signup_personal(signup_id,event_id,user_id,status,contest_account,is_ranking,type) VALUES(1,7,9,'approved','account-a',1,'official'),(2,42,10,'approved','other-event',1,'official'),(3,7,11,'pending','pending-account',1,'official')");
        jdbc.update("INSERT INTO external_app(app_id,app_name,app_key,status,external_login_enabled,external_board_enabled) VALUES(1,'同步工具','test-key',1,false,true)");
    }

    @Test void submissionUsesTheSelectedBoardsCredentialAndKeepsLegacyOtherBoards() {
        jdbc.update("INSERT INTO external_board(board_id,event_id,name) VALUES(8,7,'热身赛')");
        jdbc.update("INSERT INTO event_problem(event_id,board_id,display_id,problem,score) VALUES(7,7,'A','A',100),(7,8,'A','A',100)");
        jdbc.update("""
                INSERT INTO external_board_admission_credential (board_id, personal_signup_id, contest_account)
                VALUES (8,1,'warmup-account')
                """);
        var legacy = Map.<String,Object>of("rid", "main-1", "username", "account-a", "problem", "A", "status", "Accepted");
        var warmup = Map.<String,Object>of("rid", "warmup-1", "username", "warmup-account", "problem", "A", "status", "Accepted");
        assertThat(service.processExternalSubmissionsBatch(7L, List.of(legacy, warmup))).isEqualTo(1);
        assertThat(service.processExternalSubmissionsBatch(8L, List.of(legacy, warmup))).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT rid FROM submit_record ORDER BY board_id", String.class))
                .containsExactly("main-1", "warmup-1");
        assertThat(jdbc.queryForList("SELECT DISTINCT user_id FROM submit_record", Long.class)).containsExactly(9L);
    }

    @Test void resolverPhotoExportDownloadsZipAndExplainsMissingAccounts() throws Exception {
        String route = "/leaderboard/admin/7/resolver/photos/export";
        doAnswer(call -> {
            try (var zip = new ZipOutputStream(call.getArgument(1, OutputStream.class))) {
                zip.putNextEntry(new ZipEntry("account-a.jpg"));
                zip.write(new byte[]{1, 2, 3});
            }
            return null;
        }).when(photos).exportPhotos(eq(7L), any(OutputStream.class));
        var response = mvc.perform(get(route).header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"resolver-photos-7.zip\""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentType("application/zip"))
                .andReturn().getResponse();
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))) {
            assertThat(zip.getNextEntry().getName()).isEqualTo("account-a.jpg");
        }
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "请检查比赛账号"))
                .when(photos).exportPhotos(eq(7L), any(OutputStream.class));
        mvc.perform(get(route)).andExpect(status().isConflict())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andExpect(content().string("请检查比赛账号"));
        mvc.perform(get(route).header("Sec-Fetch-Site", "cross-site")).andExpect(status().isForbidden());
    }

    @Test void importedAndRegisteredRunnersShareAwardGroupsWithoutSharingRosterOrScoresAcrossBoards() throws Exception {
        jdbc.execute("ALTER TABLE submit_record ALTER COLUMN language SET NOT NULL");
        jdbc.execute("ALTER TABLE submit_record ALTER COLUMN code_content SET NOT NULL");
        long sibling = create("热身榜");
        open(sibling, "热身榜");
        open(7L, "历史榜");
        var config = service.getConfig(7L);
        config.setOverallGroupName("联赛总榜");
        config.setUnfrozen(false);
        service.updateConfig(config);
        jdbc.update("INSERT INTO users(user_id,number_id,real_name,major_id) VALUES (9, '009', '系统选手', 1)");
        var importResult = roster.importRoster(7L, "individual", workbook(
                List.of("学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名"),
                List.of("无标识学院", "guest-01", "001", "外部选手", "正式参赛", "否")));
        assertThat(importResult.importedCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM signup_personal WHERE event_id=7", Integer.class)).isEqualTo(2);
        var one = java.math.BigDecimal.ONE;
        var zero = java.math.BigDecimal.ZERO;
        var league = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("联赛奖项", one, one, zero, null));
        var school = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("校内奖项", one, zero, zero, null));
        var headings = List.of("学校", "学号", "姓名");
        groups.replaceMembers(7L, league.id(), workbook(headings, List.of("系统大学", "009", "系统选手"),
                List.of("无标识学院", "001", "外部选手")));
        groups.replaceMembers(7L, school.id(), workbook(headings, List.of("无标识学院", "001", "外部选手")));
        pushProblem(7L, "A");
        push(7L, "account-a", "Accepted", "system");
        assertThat(service.processExternalSubmission(7L, "guest-01", "A", "Wrong Answer", 0, "guest-source",
                "cpp", java.time.LocalDateTime.parse("2025-10-01T14:30:00"), 12, 34, "guest")).isTrue();
        mvc.perform(post("/external/board/7/submissions").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("api_key", "test-key", "submissions", List.of(Map.of(
                                "username", "guest-01", "problem", "A", "status", "Wrong Answer", "score", 0,
                                "rid", "guest-batch", "submit_time", "2025-10-01 14:35:00"))))))
                .andExpect(jsonPath("$.code").value(200));
        pushScore(Map.of("username", "guest-01", "problem", "A", "status", "Accepted", "score", 100, "rid", "guest"));
        assertThat(jdbc.queryForObject("SELECT code_content FROM submit_record WHERE rid='guest-batch'", String.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT language FROM submit_record WHERE rid='guest-batch'", String.class)).isEmpty();
        assertThat(jdbc.queryForMap("SELECT code_content, code_length, language, submit_time FROM submit_record WHERE rid='guest'"))
                .containsEntry("code_content", "guest-source").containsEntry("code_length", 12).containsEntry("language", "cpp")
                .containsEntry("submit_time", java.sql.Timestamp.valueOf("2025-10-01 14:30:00"));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM submit_record WHERE external_participant_id IS NOT NULL
                    AND user_id IS NULL AND signup_team_id IS NULL
                """, Integer.class)).isEqualTo(2);
        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.overallGroupName").value("联赛总榜"))
                .andExpect(jsonPath("$.data.rows[0].itemId").value(9))
                .andExpect(jsonPath("$.data.rows[1].name").value("外部选手"))
                .andExpect(jsonPath("$.data.rows[1].organization").value("无标识学院"))
                .andExpect(jsonPath("$.data.rows[1].organizationLogo").doesNotExist())
                .andExpect(jsonPath("$.data.rows[1].memberInfos").doesNotExist())
                .andExpect(jsonPath("$.data.rows[1].solved").value(0))
                .andExpect(jsonPath("$.data.rows[1].isStar").value(true))
                .andExpect(jsonPath("$.data.awardGroups[0].standings[1].medal").value("Silver"))
                .andExpect(jsonPath("$.data.awardGroups[1].standings[0].rank").value(1))
                .andExpect(jsonPath("$.data.awardGroups[1].standings[0].medal").value("Gold"));
        mvc.perform(get("/leaderboard/info/7"))
                .andExpect(jsonPath("$.data.signupCount").value(2));
        mvc.perform(get("/leaderboard/info/" + sibling))
                .andExpect(jsonPath("$.data.signupCount").value(1));
        mvc.perform(get("/leaderboard/" + sibling))
                .andExpect(jsonPath("$.data.overallGroupName").value("总榜"))
                .andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.awardGroups.length()").value(0));
    }

    @Test void rosterHttpReimportKeepsScoresAndMembershipAndDeleteStaysWithinItsBoard() throws Exception {
        open(7L, "外榜");
        pushProblem(7L, "A");
        var headers = List.of("学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名");
        mvc.perform(multipart("/leaderboard/admin/7/roster/import")
                        .file(workbook(headers, List.of("外校", "before", "0001", "原名", "正式参赛", "是"))).param("type", "individual"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.createdCount").value(1));
        var original = roster.list(7L).getFirst();
        long participantId = original.participantId();
        long memberId = original.members().getFirst().memberId();
        assertThat(service.processExternalSubmission(7L, "before", "A", "Accepted", 100, "source", "cpp",
                java.time.LocalDateTime.parse("2025-10-01T11:00:00"), 1, 1, "roster-reimport")).isTrue();
        var group = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("校内", java.math.BigDecimal.ONE,
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, null));
        groups.replaceMembers(7L, group.id(), workbook(List.of("学校", "学号", "姓名"), List.of("外校", "0001", "原名")));

        mvc.perform(multipart("/leaderboard/admin/7/roster/import").file(workbook(headers,
                        List.of("外校", "after", "0001", "新名", "打星参赛", "否"),
                        List.of("另一学校", "new", "0002", "新人", "正式参赛", "是"))).param("type", "individual"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdCount").value(1))
                .andExpect(jsonPath("$.data.updatedCount").value(1));
        mvc.perform(get("/leaderboard/admin/7/roster/participants"))
                .andExpect(jsonPath("$.data[0].participantId").value(participantId))
                .andExpect(jsonPath("$.data[0].members[0].memberId").value(memberId))
                .andExpect(jsonPath("$.data[0].name").value("新名"))
                .andExpect(jsonPath("$.data[0].ranked").value(false));
        assertThat(jdbc.queryForObject("SELECT external_participant_id FROM submit_record WHERE rid='roster-reimport'", Long.class))
                .isEqualTo(participantId);
        assertThat(groups.listPublic(7L, "team").getFirst().participantIds()).containsExactly(-participantId);
        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.rows[0].name").value("新名"))
                .andExpect(jsonPath("$.data.rows[0].isStar").value(true))
                .andExpect(jsonPath("$.data.awardGroups[0].standings[0].rank").value(1));

        long sibling = create("其他外榜");
        mvc.perform(delete("/leaderboard/admin/{boardId}/roster/participants/{participantId}", sibling, participantId))
                .andExpect(status().isNotFound());
        assertThat(roster.list(7L)).hasSize(2);
        mvc.perform(delete("/leaderboard/admin/7/roster/participants/{participantId}", participantId))
                .andExpect(status().isOk());
        assertThat(roster.list(7L)).singleElement().extracting(ExternalBoardRosterService.Participant::name).isEqualTo("新人");
        assertThat(groups.listPublic(7L, "team").getFirst().participantIds()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submit_record WHERE rid='roster-reimport'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM signup_personal WHERE event_id=7", Integer.class)).isEqualTo(2);
    }

    @Test void importedGpltTeamScoresRollUpFromDistinctMemberAccounts() throws Exception {
        jdbc.update("UPDATE event SET is_team=1, type='GPLT' WHERE event_id=7");
        open(7L, "天梯赛");
        pushProblem(7L, "A");
        roster.importRoster(7L, "team", workbook(List.of("队名", "学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名"),
                List.of("外校队", "外地大学", "gplt-01", "001", "队员甲", "星芒初绽", "是"),
                List.of("外校队", "外地大学", "gplt-02", "002", "队员乙", "星芒初绽", "是")));
        pushScore(Map.of("username", "gplt-01", "problem", "A", "status", "Accepted", "score", 70,
                "rid", "member-a", "submit_time", "2025-10-01 11:00:00"));
        pushScore(Map.of("username", "gplt-02", "problem", "A", "status", "Accepted", "score", 40,
                "rid", "member-b", "submit_time", "2025-10-01 11:15:00"));
        pushScore(Map.of("username", "gplt-01", "problem", "A", "status", "Wrong Answer", "score", 20,
                "rid", "lower-attempt", "submit_time", "2025-10-01 11:30:00"));
        long memberId = jdbc.queryForObject("SELECT external_member_id FROM submit_record WHERE rid='member-a'", Long.class);
        mvc.perform(get("/leaderboard/7").param("scope", "personal"))
                .andExpect(jsonPath("$.data.rows[0].itemId").value(-memberId))
                .andExpect(jsonPath("$.data.rows[0].name").value("队员甲"))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(70))
                .andExpect(jsonPath("$.data.rows[1].name").value("队员乙"))
                .andExpect(jsonPath("$.data.rows[1].totalScore").value(40));
        mvc.perform(get("/leaderboard/7").param("scope", "team"))
                .andExpect(jsonPath("$.data.rows[0].name").value("外校队"))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(110))
                .andExpect(jsonPath("$.data.rows[0].problemStatus.A.maxScore").value(200));
        mvc.perform(get("/leaderboard/submissions/7").param("userId", Long.toString(-memberId)))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.records[0].userName").value("队员甲"))
                .andExpect(jsonPath("$.data.records[0].teamName").value("外校队"));
    }

    @Test void ratingStaffFilterPreservesNonstaffTeammatesAndOtherBoards() throws Exception {
        jdbc.update("UPDATE event SET is_team=1, type='GPLT' WHERE event_id=7");
        open(7L, "正式赛");
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO users(user_id,number_id,real_name,major_id) VALUES (50,'001','出题成员',1),(62,'003','验题成员',1)");
        var header = List.of("队名", "学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名");
        roster.importRoster(7L, "team", workbook(header,
                List.of("混合队", "系统大学", "staff", "001", "出题成员", "星芒初绽", "是"),
                List.of("混合队", "系统大学", "player", "002", "普通队员", "星芒初绽", "是"),
                List.of("工作人员队", "系统大学", "tester", "003", "验题成员", "星芒初绽", "是"),
                List.of("外校队", "外校", "other", "001", "外校同号", "星芒初绽", "是")));
        for (String account : List.of("staff", "player", "tester", "other")) {
            pushScore(Map.of("username", account, "problem", "A", "status", "Accepted",
                    "score", account.equals("player") ? 60 : 100, "rid", account, "submit_time", "2025-10-01 11:00:00"));
        }
        jdbc.update("INSERT INTO external_board_rating_staff VALUES (7,50,'setter'),(7,50,'tester'),(7,62,'tester')");
        var details = service.getBoardDetail(7L, null, "team", null, null);
        assertThat(details.getRows()).extracting(row -> row.getName()).containsExactly("外校队", "混合队");
        var mixed = details.getRows().getLast();
        assertThat(mixed.getMemberIds()).hasSize(1);
        assertThat(mixed.getMembers()).isEqualTo("普通队员");
        assertThat(mixed.getTotalScore()).isEqualByComparingTo("60");
        assertThat(mixed.getProblemStatus().get("A").getMaxScore()).isEqualTo(100);
        mvc.perform(get("/leaderboard/7").param("scope", "personal"))
                .andExpect(jsonPath("$.data.rows[*].name", org.hamcrest.Matchers.contains("外校同号", "普通队员")));
        mvc.perform(get("/leaderboard/submissions/7"))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.records[*].userName", org.hamcrest.Matchers.containsInAnyOrder("普通队员", "外校同号")));
        assertThat(service.getStatistics(7L, null).getTotalSubmissions()).isEqualTo(2);
        var hiddenId = jdbc.queryForObject("SELECT submit_record_id FROM submit_record WHERE rid='staff'", Long.class);
        assertThatThrownBy(() -> service.getSubmissionCode(hiddenId)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        long sibling = create("同场其他榜");
        open(sibling, "其他榜");
        roster.importRoster(sibling, "team", workbook(header,
                List.of("混合队", "系统大学", "staff", "001", "出题成员", "星芒初绽", "是")));
        assertThat(service.getBoardDetail(sibling, null, "personal", null, null).getRows())
                .extracting(row -> row.getName()).containsExactly("出题成员");
    }

    @Test void xcpcSharedTeamScoreAndFirstSolveSurviveStaffFilteringInStandingsAndResolver() throws Exception {
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        open(7L, "正式赛");
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO users(user_id,number_id,real_name,major_id) VALUES (50,'001','出题人',1),(62,'003','验题人',1)");
        roster.importRoster(7L, "team", workbook(List.of("队名", "学校或学院", "竞赛账号", "学号", "姓名"),
                List.of("合参队", "系统大学", "mixed", "001", "出题人"),
                List.of("合参队", "系统大学", "mixed", "002", "队员乙"),
                List.of("工作人员队", "系统大学", "test", "003", "验题人")));
        for (String account : List.of("mixed", "test")) {
            pushScore(Map.of("username", account, "problem", "A", "status", "Accepted", "score",100,
                    "rid", account, "submit_time", account.equals("mixed") ? "2025-10-01 11:30:00" : "2025-10-01 11:00:00"));
        }
        jdbc.update("INSERT INTO external_board_rating_staff VALUES (7,50,'setter'),(7,62,'tester')");
        var view = service.getBoardDetail(7L, null, "team", null, null);
        assertThat(view.getRows()).hasSize(1);
        var mixed = view.getRows().getFirst();
        assertThat(mixed.getMembers()).isEqualTo("队员乙");
        assertThat(mixed.getSolved()).isEqualTo(1);
        assertThat(mixed.getRank()).isEqualTo(1);
        assertThat(mixed.getProblemStatus().get("A").getIsFirstAc()).isTrue();
        var manager = new com.cwnupaa.backend.vo.UserProfileVO();
        manager.setRole("stu_admin"); manager.setAccountStatus("normal"); manager.setPermissions(List.of("manage_contest"));
        when(photos.coverUrl(7L)).thenReturn("");
        var preview = service.previewResolver(7L, manager);
        var finalBoard = (com.cwnupaa.backend.vo.BoardVO) preview.get("finalBoard");
        assertThat(finalBoard.getRows()).singleElement().extracting(row -> row.getMembers()).isEqualTo("队员乙");
        assertThat((List<?>)preview.get("submissions")).hasSize(1);
    }

    @Test void importedLanqiaoScoreUsesLatestSubmissionAndKeepsIdentityWhenRejudged() throws Exception {
        jdbc.update("UPDATE event SET type='LANQIAO' WHERE event_id=7");
        open(7L, "蓝桥杯");
        pushProblem(7L, "A");
        roster.importRoster(7L, "individual", workbook(List.of("学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名"),
                List.of("外地大学", "lq-01", "001", "外部选手", "C/C++程序设计", "是")));
        pushScore(Map.of("username", "lq-01", "problem", "A", "status", "Accepted", "score", 80,
                "rid", "first", "submit_time", "2025-10-01 11:00:00"));
        pushScore(Map.of("username", "lq-01", "problem", "A", "status", "Wrong Answer", "score", 20,
                "rid", "latest", "submit_time", "2025-10-01 11:15:00"));
        pushScore(Map.of("problem", "A", "status", "Wrong Answer", "score", 40,
                "rid", "latest", "submit_time", "2025-10-01 11:15:00"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submit_record WHERE external_participant_id IS NOT NULL", Integer.class)).isEqualTo(2);
        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.rows[0].name").value("外部选手"))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(40));
    }

    @Test void importedTeamRosterPreventsChangingHowAnEventInterpretsItsParticipants() throws Exception {
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        roster.importRoster(7L, "team", workbook(List.of("队名", "学校或学院", "竞赛账号", "学号", "姓名"),
                List.of("外校队", "外地大学", "shared", "001", "队员甲"),
                List.of("外校队", "外地大学", "shared", "002", "队员乙")));

        var eventController = new EventController();
        var filePolicy = mock(com.cwnupaa.backend.service.FileAccessPolicy.class);
        when(filePolicy.hasPermission(any(), eq("manage_contest"))).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(eventController, "eventMapper", eventMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(eventController, "fileAccessPolicy", filePolicy);
        org.springframework.test.util.ReflectionTestUtils.setField(eventController, "fileRelationMapper", mock(FileRelationMapper.class));
        var user = new com.cwnupaa.backend.vo.UserProfileVO();
        user.setUserId(1L);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("user", user);
        var event = new com.cwnupaa.backend.dto.EventDTO();
        event.setEventId(7L);
        event.setCategoryId(1L);
        event.setTermId(1L);
        event.setName("修改后的标题");
        var start = java.time.LocalDateTime.parse("2025-10-01T10:00:00");
        event.setSignupStart(start.minusDays(2));
        event.setSignupEnd(start.minusDays(1));
        event.setEventStart(start);
        event.setEventEnd(start.plusHours(5));
        event.setMinMember(1);
        event.setMaxMember(3);

        event.setIsTeam(0);
        assertThat(eventController.update(event, request).getMsg()).contains("已有外榜导入名单");
        event.setIsTeam(1);
        event.setType("GPLT");
        assertThat(eventController.update(event, request).getMsg()).contains("已有外榜导入名单");
        event.setType(null);
        assertThat(eventController.update(event, request).getCode()).isEqualTo(200);
        assertThat(eventMapper.selectById(7L).getName()).isEqualTo("修改后的标题");
        assertThat(eventMapper.selectById(7L).getType()).isEqualTo("XCPC");
        assertThat(eventMapper.selectById(7L).getIsTeam()).isEqualTo(1);
    }

    @SafeVarargs
    private static MockMultipartFile workbook(List<String> header, List<String>... values) throws Exception {
        try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = book.createSheet();
            List<List<String>> rows = new java.util.ArrayList<>();
            rows.add(header);
            rows.addAll(List.of(values));
            for (int i = 0; i < rows.size(); i++) {
                var row = sheet.createRow(i);
                for (int j = 0; j < rows.get(i).size(); j++) row.createCell(j).setCellValue(rows.get(i).get(j));
            }
            book.write(bytes);
            return new MockMultipartFile("file", "roster.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes.toByteArray());
        }
    }

    @Test void unchangedPushPayloadsAreIsolatedAndRejudgesUpdateOnlyTheirBoard() throws Exception {
        long second = create("第二外榜");
        pushProblem(7L, "历史题目"); pushProblem(second, "独立题目");
        push(7L, "account-a", "Accepted", "legacy-code");
        push(second, "account-a", "Wrong Answer", "new-code");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT event_id FROM submit_record WHERE board_id=?", Long.class, second)).isEqualTo(7L);
        assertThat(jdbc.queryForObject("SELECT problem_name FROM submit_record WHERE board_id=?", String.class, second)).isEqualTo("独立题目");
        assertThat(jdbc.queryForObject("SELECT time_usage FROM submit_record WHERE board_id=?", Integer.class, second)).isEqualTo(12);
        push(second, "account-a", "Accepted", "updated-code");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT code_content FROM submit_record WHERE board_id=7", String.class)).isEqualTo("legacy-code");
        assertThat(jdbc.queryForObject("SELECT code_content FROM submit_record WHERE board_id=?", String.class, second)).isEqualTo("updated-code");
        open(7L, "历史榜"); open(second, "独立榜");
        // The title is the parent competition; each board keeps its own session name.
        mvc.perform(get("/leaderboard/" + second)).andExpect(jsonPath("$.data.boardId").value(second))
            .andExpect(jsonPath("$.data.eventId").value(7)).andExpect(jsonPath("$.data.title").value("比赛甲"))
            .andExpect(jsonPath("$.data.sessionName").value("独立榜"))
            .andExpect(jsonPath("$.data.rows[0].solved").value(1));
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.title").value("比赛甲"))
            .andExpect(jsonPath("$.data.sessionName").value("历史榜"));
        mvc.perform(get("/leaderboard/" + second + "/stats")).andExpect(jsonPath("$.data.totalSubmissions").value(1));
        assertThat(service.ratingBoardId(7L)).isEqualTo(7L);
    }

    @Test void apiColorsFollowProblemsAndResurfaceAfterClearingAnOverride() throws Exception {
        var original = Map.of("display_id", "A", "title", "原题", "source_problem_id", "101", "color", "#bc122e");
        problemSnapshot(7, true, 200, original);
        open(7, "历史榜");
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[0].color").value("#BC122E"));

        // A manual color may already exist on a board upgraded from the previous release.
        jdbc.update("INSERT INTO external_board_balloon_color SELECT board_id, relation_id, '#844DD0' FROM event_problem WHERE board_id=7");
        var moved = new java.util.HashMap<>(Map.of("display_id", "B", "title", "新题名", "source_problem_id", "101"));
        moved.put("color", "#007799");
        problemSnapshot(7, true, 200, moved);
        moved.remove("color");
        problemSnapshot(7, true, 200, moved);
        open(7, "新场次名");
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[0].id").value("B"))
                .andExpect(jsonPath("$.data.problems[0].color").value("#844DD0"));

        balloons.setColors(7, List.of(new BoardBalloonService.ColorSetting("B", "")));
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[0].color").value("#007799"));
        moved.put("color", "#abcdef");
        problemSnapshot(7, false, 200, moved);
        problemSnapshot(7, false, 400, Map.of("display_id", "B", "title", "新题名", "color", "invalid"));
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[0].color").value("#ABCDEF"));
        moved.put("color", null);
        problemSnapshot(7, false, 200, moved);
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[0].color").isEmpty());
    }

    @Test void fullSnapshotRenumbersAndRenamesWithoutMovingSubmissionsToAnotherProblem() throws Exception {
        long other = create("另一外榜");
        pushProblem(other, "另一外榜题目");
        var original = Map.of("display_id", "A", "title", "原题", "source_problem_id", "100");
        var second = Map.of("display_id", "B", "title", "另一题", "source_problem_id", "101");
        problemSnapshot(7, true, 200, original, second);
        push(7, "account-a", "Accepted", "kept-source-code");
        long submission = jdbc.queryForObject("SELECT submit_record_id FROM submit_record WHERE board_id=7", Long.class);
        long relation = jdbc.queryForObject("SELECT problem_relation_id FROM submit_record WHERE board_id=7", Long.class);
        jdbc.update("INSERT INTO external_board_balloon_color VALUES (7, ?, '#844DD0')", relation);

        var moved = Map.of("display_id", "B", "title", "改名后的题目", "source_problem_id", "100");
        var swapped = Map.of("display_id", "A", "title", "另一题", "source_problem_id", "101");
        problemSnapshot(7, true, 200, moved, swapped);
        problemSnapshot(7, true, 200, moved, swapped);
        open(7L, "历史榜");
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.problems[1].name").value("改名后的题目"))
                .andExpect(jsonPath("$.data.problems[1].color").value("#844DD0"))
                .andExpect(jsonPath("$.data.problems[0].color").isEmpty())
                .andExpect(jsonPath("$.data.rows[0].problemStatus.B.status").value("AC"));
        mvc.perform(get("/leaderboard/submissions/7").param("problemId", "B"))
                .andExpect(jsonPath("$.data.records[0].submissionId").value(submission))
                .andExpect(jsonPath("$.data.records[0].problemName").value("改名后的题目"));
        push(7, "account-a", "Accepted", "rejudged");
        assertThat(jdbc.queryForObject("SELECT problem_id FROM submit_record WHERE submit_record_id=?", String.class, submission)).isEqualTo("B");

        var replacement = Map.of("display_id", "B", "title", "替换题", "source_problem_id", "102");
        problemSnapshot(7, true, 200, swapped, replacement);
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.rows[0].solved").value(0));
        mvc.perform(get("/leaderboard/7/stats")).andExpect(jsonPath("$.data.totalSubmissions").value(0));
        mvc.perform(get("/leaderboard/submissions/7").param("problemId", "B")).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/leaderboard/submission/" + submission + "/code")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT problem_relation_id FROM submit_record WHERE submit_record_id=?", Long.class, submission)).isEqualTo(relation);
        assertThat(service.getConfig(other).getProblems()).extracting(ExternalBoardConfigDTO.ProblemConfig::getName).containsExactly("另一外榜题目");

        problemSnapshot(7, true, 200, Map.of("display_id", "C", "title", "恢复的题目", "source_problem_id", "100"));
        mvc.perform(get("/leaderboard/submissions/7").param("problemId", "C"))
                .andExpect(jsonPath("$.data.records[0].submissionId").value(submission))
                .andExpect(jsonPath("$.data.records[0].problemName").value("恢复的题目"));
    }

    @Test void legacySnapshotCanRenameRenumberAddAndRemoveAndRejectInvalidLists() throws Exception {
        pushProblem(7, "原题");
        push(7, "account-a", "Accepted", "old");
        var renamed = Map.of("display_id", "A", "title", "改名");
        var moved = Map.of("display_id", "C", "title", "改名");
        var added = Map.of("display_id", "D", "title", "新增");
        problemSnapshot(7, null, 200, renamed);
        assertThat(jdbc.queryForObject("SELECT problem_name FROM submit_record", String.class)).isEqualTo("改名");
        problemSnapshot(7, null, 200, moved, added);
        assertThat(jdbc.queryForObject("SELECT problem_id FROM submit_record", String.class)).isEqualTo("C");
        problemSnapshot(7, true, 400, added, added);
        problemSnapshot(7, false, 200, Map.of("display_id", "D", "title", "局部修改"));
        assertThat(service.getConfig(7L).getProblems()).extracting(ExternalBoardConfigDTO.ProblemConfig::getDisplayId).containsExactly("C", "D");

        problemSnapshot(7, null, 200, added);
        assertThat(service.getConfig(7L).getProblems()).extracting(ExternalBoardConfigDTO.ProblemConfig::getDisplayId).containsExactly("D");
        problemSnapshot(7, null, 200);
        assertThat(service.getConfig(7L).getProblems()).hasSize(1);
        problemSnapshot(7, true, 200);
        assertThat(service.getConfig(7L).getProblems()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record", Integer.class)).isEqualTo(1);
    }

    @SafeVarargs
    private final void problemSnapshot(long boardId, Boolean full, int code, Map<String, String>... problems) throws Exception {
        Map<String, Object> payload = new java.util.HashMap<>(Map.of("api_key", "test-key", "problems", List.of(problems)));
        if (full != null) payload.put("full_snapshot", full);
        mvc.perform(post("/external/board/" + boardId + "/problems").contentType("application/json")
                .content(json.writeValueAsString(payload))).andExpect(jsonPath("$.code").value(code));
    }

    @Test void adminParticipantListUsesFinalRanksAndFallsBackToRosterBeforeEnd() throws Exception {
        var manager = new com.cwnupaa.backend.vo.UserProfileVO();
        manager.setRole("stu_admin"); manager.setAccountStatus("normal"); manager.setPermissions(List.of("manage_contest"));
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type) VALUES (91,7,'Later','approved',1,'girl'), (92,7,'Winner','approved',1,'official'), (93,7,'Star','approved',0,'girl')");
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid) VALUES " +
                "(7,7,91,'A','2025-10-01 14:30:00','Accepted',100,'a'),(7,7,92,'A','2025-10-01 11:00:00','Accepted',100,'b'),(7,7,93,'A','2025-10-01 10:30:00','Accepted',100,'c')");
        // Board is closed and frozen; admin must still see its final result.
        mvc.perform(get("/leaderboard/admin/7/resolver/participants").requestAttr("user", manager))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.data.rankUnavailable").value(false))
                .andExpect(jsonPath("$.data.participants[0].name").value("Star"))
                .andExpect(jsonPath("$.data.participants[0].isStar").value(true))
                .andExpect(jsonPath("$.data.participants[1].name").value("Winner"))
                .andExpect(jsonPath("$.data.participants[1].rank").value(1))
                .andExpect(jsonPath("$.data.participants[2].name").value("Later"))
                .andExpect(jsonPath("$.data.participants[2].isGirl").value(true))
                .andExpect(jsonPath("$.data.participants[2].solved").value(1))
                .andExpect(jsonPath("$.data.participants[2].contestAccount").doesNotExist());
        jdbc.update("UPDATE external_board SET actual_end_time=? WHERE board_id=7", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now(CONTEST_ZONE).plusHours(1)));
        mvc.perform(get("/leaderboard/admin/7/resolver/participants").requestAttr("user", manager))
                .andExpect(jsonPath("$.data.rankUnavailable").value(true))
                .andExpect(jsonPath("$.data.participants.length()").value(3))
                .andExpect(jsonPath("$.data.participants[0].rank").doesNotExist())
                .andExpect(jsonPath("$.data.participants[0].solved").doesNotExist())
                .andExpect(jsonPath("$.data.participants[0].penalty").doesNotExist());
    }

    @Test void adminResolverPreviewUsesCurrentSubmissionsDuringTheContest() throws Exception {
        var now = java.time.LocalDateTime.now(CONTEST_ZONE);
        var manager = new com.cwnupaa.backend.vo.UserProfileVO();
        manager.setUserId(99L);
        manager.setRole("stu_admin");
        manager.setAccountStatus("normal");
        manager.setPermissions(List.of("manage_contest"));
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("""
                UPDATE external_board SET is_external_open=true,resolver_enabled=true,actual_start_time=?,actual_end_time=?,freeze_time=?
                WHERE board_id=7
                """, now.minusHours(2), now.plusHours(1), now.minusMinutes(20));
        jdbc.update("""
                INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type)
                VALUES (91,7,'测试队','approved',1,'official'),
                       (92,7,'未提交队','approved',1,'official'),
                       (93,7,'错答队','approved',1,'official')
                """);
        pushProblem(7L, "A");
        jdbc.update("""
                INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid)
                VALUES (7,7,91,'A',?,'Accepted',100,'current'),(7,7,91,'A',?,'Accepted',100,'future'),
                       (7,7,93,'A',?,'Wrong Answer',0,'wrong')
                """, now.minusMinutes(10), now.plusMinutes(10), now.minusMinutes(40));
        when(photos.coverUrl(7L)).thenReturn("");
        when(resolverEngine.generate(any(), any(), anyList(), anyBoolean(), any())).thenAnswer(invocation ->
                new ResolverEngineService().generate(invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2), invocation.getArgument(3), invocation.getArgument(4)));

        mvc.perform(post("/leaderboard/7/resolver")).andExpect(status().isForbidden());
        mvc.perform(post("/leaderboard/admin/7/resolver/preview").requestAttr("user", manager)
                        .header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.frozenBoard.rows[2].itemId").value(92))
                .andExpect(jsonPath("$.data.frozenBoard.rows[*].submitted", org.hamcrest.Matchers.contains(true, true, false)))
                .andExpect(jsonPath("$.data.finalBoard.rows[*].itemId", org.hamcrest.Matchers.contains(91, 93, 92)))
                .andExpect(jsonPath("$.data.finalBoard.rows[*].submitted", org.hamcrest.Matchers.contains(true, true, false)))
                .andExpect(jsonPath("$.data.finalBoard.rows[0].solved").value(1))
                .andExpect(jsonPath("$.data.submissions.length()").value(2))
                .andExpect(jsonPath("$.data.submissions[1].frozen").value(true))
                .andExpect(jsonPath("$.data.resolutionSteps[?(@.type=='judge')].participantId")
                        .value(org.hamcrest.Matchers.contains(91)));
    }

    @Test void xcpcPenaltyAgreesBetweenThePublicBoardAndTheResolverSnapshots() throws Exception {
        open(7L, "历史榜");
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("""
                UPDATE external_board SET resolver_enabled=true,actual_start_time='2025-10-01 10:00:00',
                      freeze_time='2025-10-01 10:02:00' WHERE board_id=7
                """);
        jdbc.update("""
                INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type) VALUES
                (91,7,'Later in the minute','approved',1,'official'),
                (92,7,'Earlier in the minute','approved',1,'official')
                """);
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO event_problem(event_id,board_id,display_id,problem,score) VALUES(7,7,'B','B',100),(7,7,'C','C',100)");
        jdbc.update("""
                INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid) VALUES
                (7,7,91,'A','2025-10-01 10:00:10','Compilation_Error',0,'ce'),
                (7,7,91,'A','2025-10-01 10:00:20','Wrong Answer',0,'wa'),
                (7,7,91,'A','2025-10-01 10:00:30','Judging',0,'pending'),
                (7,7,91,'A','2025-10-01 10:01:59.999','Accepted',100,'ac-a'),
                (7,7,91,'A','2025-10-01 10:02:10','Wrong Answer',0,'wa-after-ac'),
                (7,7,91,'B','2025-10-01 10:02:59.999','Accepted',100,'ac-b'),
                (7,7,91,'C','2025-10-01 10:03:05','Wrong Answer',0,'wa-unsolved'),
                (7,7,92,'A','2025-10-01 10:00:05','Runtime Error',0,'re-other'),
                (7,7,92,'A','2025-10-01 10:01:01.001','Accepted',100,'ac-a-other'),
                (7,7,92,'B','2025-10-01 10:02:01.001','Accepted',100,'ac-b-other')
                """);
        when(photos.coverUrl(7L)).thenReturn("");
        when(resolverEngine.generate(any(), any(), anyList(), anyBoolean(), any())).thenAnswer(invocation ->
                new ResolverEngineService().generate(invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2), invocation.getArgument(3), invocation.getArgument(4)));

        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.rows[*].rank", org.hamcrest.Matchers.contains(1, 1)))
                .andExpect(jsonPath("$.data.rows[*].penalty", org.hamcrest.Matchers.contains(23, 23)))
                .andExpect(jsonPath("$.data.rows[*].penaltyMillis", org.hamcrest.Matchers.contains(1_380_000, 1_380_000)))
                .andExpect(jsonPath("$.data.rows[*].problemStatus.A.tryCount", org.hamcrest.Matchers.contains(2, 2)));
        mvc.perform(post("/leaderboard/7/resolver"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.frozenBoard.rows[*].penalty", org.hamcrest.Matchers.contains(21, 21)))
                .andExpect(jsonPath("$.data.finalBoard.rows[*].rank", org.hamcrest.Matchers.contains(1, 1)))
                .andExpect(jsonPath("$.data.finalBoard.rows[*].penalty", org.hamcrest.Matchers.contains(23, 23)))
                .andExpect(jsonPath("$.data.submissions[?(@.result=='Compilation_Error')].penalized",
                        org.hamcrest.Matchers.contains(false)));
    }

    @Test void spreadsheetExportIncludesGroupMedalsAndConfiguredAwardsFromTheVisibleSnapshot() throws Exception {
        open(7L, "历史榜");
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("UPDATE external_board SET is_unfrozen=false,freeze_time='2025-10-01 12:00:00' WHERE board_id=7");
        jdbc.update("""
                INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type) VALUES
                (91,7,'Visible solve','approved',1,'official'),(92,7,'Frozen solve','approved',1,'official')
                """);
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO event_problem(event_id,board_id,display_id,problem,score) VALUES(7,7,'B','B',100)");
        jdbc.update("""
                INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid) VALUES
                (7,7,91,'A','2025-10-01 11:00:00','Accepted',100,'visible'),
                (7,7,92,'B','2025-10-01 12:30:00','Accepted',100,'frozen')
                """);
        var zero = java.math.BigDecimal.ZERO;
        var goldAndFirstSolve = new ExternalBoardAwardGroupService.AwardOptions(true, false, false, true, false, false);
        var podiumOnly = new ExternalBoardAwardGroupService.AwardOptions(false, true, false, false, false, false);
        var medals = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("奖牌组", java.math.BigDecimal.ONE, zero, zero, goldAndFirstSolve));
        var podium = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("名次组", zero, zero, zero, podiumOnly));
        for (long groupId : List.of(medals.id(), podium.id())) {
            jdbc.update("INSERT INTO external_board_award_group_member(group_id,participant_id) VALUES(?,91),(?,92)", groupId, groupId);
        }
        String medalGroup = "$.data.exportGroupAwards['%d']".formatted(medals.id());
        String podiumGroup = "$.data.exportGroupAwards['%d']".formatted(podium.id());
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.exportGroupAwards").doesNotExist());
        mvc.perform(get("/leaderboard/7").param("exportGroupAwards", "true"))
                .andExpect(jsonPath(medalGroup + "['91']", org.hamcrest.Matchers.contains("Gold", "First Solve A")))
                .andExpect(jsonPath(medalGroup + "['92']").doesNotExist())
                .andExpect(jsonPath(podiumGroup + "['91'][0]").value("冠军 Champion"));
        jdbc.update("UPDATE external_board SET is_unfrozen=true WHERE board_id=7");
        mvc.perform(get("/leaderboard/7").param("exportGroupAwards", "true"))
                .andExpect(jsonPath(medalGroup + "['92']", org.hamcrest.Matchers.contains("First Solve B")));
    }

    @Test void overallAndGroupMedalModesAreIndependentAndRecalculateWhenATeamSubmits() throws Exception {
        open(7L, "历史榜");
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("""
                INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type) VALUES
                (91,7,'Accepted','approved',1,'official'),(92,7,'Wrong Answer','approved',1,'official'),
                (93,7,'No Submission','approved',1,'official'),(94,7,'Star','approved',0,'star')
                """);
        pushProblem(7L, "A");
        jdbc.update("""
                INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid)
                VALUES (7,7,91,'A','2025-10-01 11:00:00','Accepted',100,'ac'),
                       (7,7,92,'A','2025-10-01 11:30:00','Wrong Answer',0,'wa'),
                       (7,7,94,'A','2025-10-01 10:30:00','Accepted',100,'star')
                """);
        var config = service.getConfig(7L);
        config.setConfigSection("resolver");
        config.getMedalConfig().setBronze(1);
        config.getMedalConfig().setProportionalMedals(true);
        service.updateConfig(config);
        var zero = java.math.BigDecimal.ZERO;
        var one = java.math.BigDecimal.ONE;
        var proportional = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("动态组", zero, zero, zero, null, true));
        var fixed = groups.create(7L, new ExternalBoardAwardGroupService.GroupRequest("固定组", zero, one, zero, null, false));
        for (var group : List.of(proportional, fixed)) {
            for (long id : List.of(91L, 92L, 93L, 94L)) {
                jdbc.update("INSERT INTO external_board_award_group_member (group_id,participant_id,is_ranking) VALUES(?,?,?)",
                        group.id(), id, id != 94L);
            }
        }
        var view = service.getBoardDetail(7L, null, "team", null, null);
        assertThat(view.getRows()).filteredOn(row -> row.getMedal() != null)
                .extracting(com.cwnupaa.backend.vo.RankItemVO::getItemId, com.cwnupaa.backend.vo.RankItemVO::getMedal)
                .containsExactly(tuple(91L, "Gold"), tuple(92L, "Silver"));
        var views = view.getAwardGroups();
        assertThat(views.getFirst().standings()).filteredOn(r -> r.medal() != null)
                .extracting(r -> r.itemId(), r -> r.medal()).containsExactly(tuple(91L, "Gold"), tuple(92L, "Silver"));
        assertThat(views.getLast().standings()).filteredOn(r -> r.medal() != null)
                .extracting(r -> r.itemId(), r -> r.medal()).containsExactly(tuple(91L, "Silver"));
        jdbc.update("""
                INSERT INTO submit_record(event_id,board_id,signup_team_id,problem_id,submit_time,result,score,rid)
                VALUES (7,7,93,'A','2025-10-01 11:50:00','Wrong Answer',0,'new')
                """);
        var refreshed = service.getBoardDetail(7L, null, "team", null, null);
        assertThat(refreshed.getRows()).filteredOn(row -> row.getItemId() == 93L).singleElement()
                .satisfies(row -> assertThat(row.getMedal()).isEqualTo("Silver"));
        config.getMedalConfig().setProportionalMedals(false);
        service.updateConfig(config);
        assertThat(service.getBoardDetail(7L, null, "team", null, null).getRows()).filteredOn(row -> row.getMedal() != null)
                .extracting(com.cwnupaa.backend.vo.RankItemVO::getItemId, com.cwnupaa.backend.vo.RankItemVO::getMedal)
                .containsExactly(tuple(91L, "Bronze"));
    }

    @Test void xcpcExcludesOutOfContestSubmissionsButOtherFormatsKeepTheirExistingWindow() throws Exception {
        pushProblem(7L, "A");
        jdbc.update("INSERT INTO submit_record(event_id,board_id,user_id,problem_id,submit_time,result,score,rid) VALUES " +
                "(7,7,9,'A','2025-10-01 09:59:59','Accepted',100,'before')," +
                "(7,7,9,'A','2025-10-01 10:00:00','Wrong Answer',0,'start')," +
                "(7,7,9,'A','2025-10-01 15:00:00','Accepted',100,'end')," +
                "(7,7,9,'A','2025-10-01 15:00:01','Accepted',100,'after')");
        open(7L, "历史榜");
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.rows[0].solved").value(1))
                .andExpect(jsonPath("$.data.rows[0].problemStatus.A.tryCount").value(2))
                .andExpect(jsonPath("$.data.problems[0].submitted").value(2));
        mvc.perform(get("/leaderboard/7/stats")).andExpect(jsonPath("$.data.totalSubmissions").value(2));
        mvc.perform(get("/leaderboard/submissions/7")).andExpect(jsonPath("$.data.total").value(2));
        jdbc.update("UPDATE event SET type='LANQIAO' WHERE event_id=7");
        mvc.perform(get("/leaderboard/submissions/7")).andExpect(jsonPath("$.data.total").value(4));
        mvc.perform(get("/leaderboard/7/stats")).andExpect(jsonPath("$.data.totalSubmissions").value(4));
    }

    @Test void playbackPreferencesPersistPerBoardWithoutChangingOtherBoard() throws Exception {
        long other = create("另一榜");
        ExternalBoardConfigDTO config = service.getConfig(7L);
        assertThat(config.getResolverSingleStep()).isTrue();
        assertThat(config.getResolverSpeed()).isEqualTo(1.0);
        config.setName("历史榜"); config.setResolverSingleStep(false); config.setResolverSpeed(2.5);
        service.updateConfig(config);
        assertThat(service.getConfig(7L).getResolverSingleStep()).isFalse();
        assertThat(service.getConfig(7L).getResolverSpeed()).isEqualTo(2.5);
        assertThat(service.getConfig(other).getResolverSingleStep()).isTrue();
        assertThat(service.getConfig(other).getResolverSpeed()).isEqualTo(1.0);
    }

    @Test void scoredBoardsApplyConfiguredPointsToExactSubmissionRatios() throws Exception {
        jdbc.update("UPDATE event SET type='LANQIAO' WHERE event_id=7");
        problemSnapshot(7L, true, 200, Map.of("display_id", "A", "title", "比例题", "score", "125.0"));
        problemSnapshot(7L, true, 200, Map.of("display_id", "A", "title", "比例题"));
        open(7L, "正式赛");
        var submission = new java.util.HashMap<String, Object>(Map.of(
                "username", "account-a", "problem", "A", "status", "Wrong Answer",
                "score", "12.5", "rid", "decimal", "submit_time", "2025-10-01 11:00:00"));
        pushScore(submission);
        assertScoreViews("personal", 16, 125);

        // A whole-percent sender would turn 1/8 into 13%. The exact fraction earns 16, not 17.
        submission.putAll(Map.of("score", 13, "raw_score", 1, "raw_max_score", 8));
        pushScore(submission);
        assertScoreViews("personal", 16, 125);

        // Rejudges from older senders must clear the previous raw ratio.
        submission.remove("raw_score");
        submission.remove("raw_max_score");
        submission.put("score", 20);
        pushScore(submission);
        assertScoreViews("personal", 25, 125);
        submission.putAll(Map.of("rid", "lanqiao-last", "score", 10, "submit_time", "2025-10-01 11:00:30"));
        pushScore(submission);
        assertScoreViews("personal", 13, 125);

        jdbc.update("UPDATE event SET type='GPLT', is_team=1 WHERE event_id=7");
        jdbc.update("INSERT INTO signup_team(signup_id,event_id,team_name,status,is_ranking,type) VALUES(91,7,'队伍','approved',1,'official')");
        jdbc.update("INSERT INTO signup_team_detail(detail_id,signup_team_id,user_id,member_order,contest_account) VALUES(1,91,9,1,'member-a')");
        submission.putAll(Map.of("username", "member-a", "score", 29, "raw_score", 2, "raw_max_score", 7,
                "rid", "best", "submit_time", "2025-10-01 11:01:00"));
        pushScore(submission);
        assertScoreViews("personal", 35.71, 125, "35.71/125.00");
        assertScoreViews("team", 35.71, 125, "35.71/125.00");
        problemSnapshot(7L, true, 200, Map.of("display_id", "A", "title", "比例题", "score", "80"));
        assertScoreViews("personal", 22.86, 80, "22.86/80.00");
        assertScoreViews("team", 22.86, 80, "22.86/80.00");
        submission.putAll(Map.of("rid", "later-lower", "score", 14, "raw_score", 1, "submit_time", "2025-10-01 11:02:00"));
        pushScore(submission);
        assertScoreViews("team", 22.86, 80, "11.43/80.00");
    }

    @Test void gpltRanksAndStatsUseDecimalScoresFromBothRawAndPercentagePushes() throws Exception {
        jdbc.update("UPDATE event SET type='GPLT' WHERE event_id=7");
        jdbc.update("INSERT INTO signup_personal(signup_id,event_id,user_id,status,contest_account,is_ranking,type) VALUES(4,7,10,'approved','account-b',1,'official')");
        problemSnapshot(7L, true, 200, Map.of("display_id", "A", "title", "小数计分题", "score", "5"));
        open(7L, "天梯赛");
        pushScore(Map.of("username", "account-a", "problem", "A", "status", "Wrong Answer",
                "score", 85, "rid", "higher", "submit_time", "2025-10-01 11:00:00"));
        pushScore(Map.of("username", "account-b", "problem", "A", "status", "Wrong Answer",
                "raw_score", 4.125, "raw_max_score", 5, "rid", "lower", "submit_time", "2025-10-01 10:30:00"));
        mvc.perform(get("/leaderboard/7").param("scope", "personal").param("exportGroupAwards", "true"))
                .andExpect(jsonPath("$.data.rows[0].itemId").value(9))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(4.25))
                .andExpect(jsonPath("$.data.rows[1].totalScore").value(4.13))
                .andExpect(jsonPath("$.data.problems[0].maxScore").value(4.25))
                .andExpect(jsonPath("$.data.problems[0].minScore").value(4.13))
                .andExpect(jsonPath("$.data.problems[0].avgScore").value(4.19));
        mvc.perform(get("/leaderboard/7/stats"))
                .andExpect(jsonPath("$.data.submissionChart[0].acCount").value(0))
                .andExpect(jsonPath("$.data.submissionChart[0].waCount").value(2));
    }

    @Test void lanqiaoPrecisionIsOptionalAndOnlyAffectsTheConfiguredBoard() throws Exception {
        jdbc.update("UPDATE event SET type='LANQIAO' WHERE event_id=7");
        long sibling = create("整数场次");
        for (long boardId : List.of(7L, sibling)) {
            problemSnapshot(boardId, true, 200,
                    Map.of("display_id", "A", "title", "部分正确", "score", "5"),
                    Map.of("display_id", "B", "title", "小数求和", "score", "1"));
            open(boardId, boardId == 7L ? "小数场次" : "整数场次");
            pushScore(boardId, Map.of("username", "account-a", "problem", "A", "status", "Accepted",
                    "score", 100, "rid", "first", "submit_time", "2025-10-01 11:00:00"));
            pushScore(boardId, Map.of("username", "account-a", "problem", "A", "status", "Wrong Answer",
                    "raw_score", 4.9, "raw_max_score", 5, "rid", "last", "submit_time", "2025-10-01 11:01:00"));
            pushScore(boardId, Map.of("username", "account-a", "problem", "B", "status", "Wrong Answer",
                    "score", "33.5", "rid", "other", "submit_time", "2025-10-01 11:02:00"));
        }

        var config = service.getConfig(7L);
        assertThat(config.getScorePrecision()).isNull();
        config.setScorePrecision(2);
        service.updateConfig(config);
        mvc.perform(get("/leaderboard/admin/config/7"))
                .andExpect(jsonPath("$.data.scorePrecision").value(2));
        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.scorePrecision").value(2))
                .andExpect(jsonPath("$.data.rows[0].problemStatus.A.score").value(4.9))
                .andExpect(jsonPath("$.data.rows[0].problemStatus.B.score").value(0.34))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(5.24))
                .andExpect(jsonPath("$.data.problems[0].maxScore").value(4.9))
                .andExpect(jsonPath("$.data.problems[0].minScore").value(4.9))
                .andExpect(jsonPath("$.data.problems[0].avgScore").value(4.9));
        mvc.perform(get("/leaderboard/submissions/7").param("problemId", "A"))
                .andExpect(jsonPath("$.data.records[0].scoreDisplay").value("4.90/5.00"));
        mvc.perform(get("/leaderboard/7/stats"))
                .andExpect(jsonPath("$.data.submissionChart[0].acCount").value(1));

        mvc.perform(get("/leaderboard/" + sibling))
                .andExpect(jsonPath("$.data.scorePrecision").value(0))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(5));
        mvc.perform(get("/leaderboard/" + sibling + "/stats"))
                .andExpect(jsonPath("$.data.submissionChart[0].acCount").value(2));

        config.setScorePrecision(null);
        service.updateConfig(config);
        assertThat(service.getConfig(7L).getScorePrecision()).isEqualTo(2);
        config.setScorePrecision(0);
        service.updateConfig(config);
        mvc.perform(get("/leaderboard/7"))
                .andExpect(jsonPath("$.data.scorePrecision").value(0))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(5));
    }

    @Test void lanqiaoUsesProportionalMedalsWithTiesAndSubmissionEligibilityAtBothPrecisions() throws Exception {
        jdbc.update("UPDATE event SET type='LANQIAO' WHERE event_id=7");
        jdbc.update("UPDATE signup_personal SET type='C/C++程序设计' WHERE signup_id=1");
        pushProblem(7L, "奖牌测试");
        open(7L, "蓝桥杯");
        for (int userId = 20; userId <= 31; userId++) {
            int ranking = userId == 31 ? 0 : 1;
            jdbc.update("INSERT INTO signup_personal(signup_id,event_id,user_id,status,contest_account,is_ranking,type) "
                    + "VALUES(?,7,?,'approved',?,?,'C/C++程序设计')", userId, userId, "account-" + userId, ranking);
        }
        for (int userId = 20; userId <= 29; userId++) {
            int score = userId <= 21 ? 80 : 80 - userId;
            pushScore(Map.of("username", "account-" + userId, "problem", "A", "status", "Wrong Answer",
                    "score", score, "rid", "official-" + userId, "submit_time", "2025-10-01 11:00:00"));
        }
        pushScore(Map.of("username", "account-a", "problem", "A", "status", "Wrong Answer",
                "score", 80, "rid", "official-a", "submit_time", "2025-10-01 11:00:00"));
        pushScore(Map.of("username", "account-31", "problem", "A", "status", "Accepted",
                "score", 100, "rid", "star", "submit_time", "2025-10-01 11:00:00"));

        var config = service.getConfig(7L);
        for (int precision : List.of(0, 2)) {
            config.setScorePrecision(precision);
            service.updateConfig(config);
            var rows = service.getBoardDetail(7L, null, "personal", null, null).getRows();
            assertThat(rows).filteredOn(row -> "Gold".equals(row.getMedal()))
                    .extracting(row -> row.getItemId()).containsExactlyInAnyOrder(9L, 20L, 21L);
            assertThat(rows).filteredOn(row -> "Silver".equals(row.getMedal())).hasSize(4);
            assertThat(rows).filteredOn(row -> "Bronze".equals(row.getMedal())).hasSize(4);
            assertThat(rows).filteredOn(row -> row.getItemId() >= 30).hasSize(2)
                    .allSatisfy(row -> assertThat(row.getMedal()).isNull());
        }
    }

    private void pushScore(Map<String, Object> row) throws Exception {
        pushScore(7L, row);
    }

    private void pushScore(long boardId, Map<String, Object> row) throws Exception {
        mvc.perform(post("/external/board/" + boardId + "/submissions").contentType("application/json")
                .content(json.writeValueAsString(Map.of("api_key", "test-key", "submissions", List.of(row)))))
                .andExpect(jsonPath("$.code").value(200));
    }

    private void assertScoreViews(String scope, int score, int maximum) throws Exception {
        assertScoreViews(scope, score, maximum, score + "/" + maximum);
    }

    private void assertScoreViews(String scope, double score, int maximum, String scoreDisplay) throws Exception {
        mvc.perform(get("/leaderboard/7").param("scope", scope))
                .andExpect(jsonPath("$.data.problems[0].score").value(maximum))
                .andExpect(jsonPath("$.data.rows[0].problemStatus.A.score").value(score))
                .andExpect(jsonPath("$.data.rows[0].totalScore").value(score));
        mvc.perform(get("/leaderboard/submissions/7"))
                .andExpect(jsonPath("$.data.records[0].scoreDisplay").value(scoreDisplay));
    }

    @Test void awardAndDisplaySettingsRoundTripAndRemainIsolated() {
        var config = service.getConfig(7L);
        assertThat(config.getResolverSettings().getAwards().getShowMedals()).isTrue();
        config.setName("历史榜");
        var settings = config.getResolverSettings();
        settings.getAwards().setGoldLabel("金奖");
        settings.getDisplay().setTheme("light");
        var custom = new ResolverSettingsDTO.CustomAward();
        custom.setCitation("特别奖"); custom.setParticipantIds(List.of(9L));
        settings.getAwards().setCustomAwards(List.of(custom));
        service.updateConfig(config);
        var restored = service.getConfig(7L).getResolverSettings();
        assertThat(restored.getAwards().getGoldLabel()).isEqualTo("金奖");
        assertThat(restored.getAwards().getCustomAwards().get(0).getParticipantIds()).containsExactly(9L);
        assertThat(restored.getDisplay().getTheme()).isEqualTo("light");
    }

    @Test void practiceLinkIsIsolatedAndCanBeClearedWithoutAffectingOlderEditors() throws Exception {
        long sibling = create("其他场次");
        open(sibling, "其他场次");
        var settings = new HashMap<String, Object>(Map.of("boardId", 7, "name", "历史榜",
                "configSection", "board", "isExternalOpen", true));
        String link = "https://contest.example.org/contest/42?tab=problems&lang=zh#practice";
        settings.put("practiceUrl", "  " + link + "  ");
        updateBoardConfig(settings).andExpect(jsonPath("$.code").value(200));

        mvc.perform(get("/leaderboard/admin/config/7")).andExpect(jsonPath("$.data.practiceUrl").value(link));
        mvc.perform(get("/leaderboard/info/7")).andExpect(jsonPath("$.data.practiceUrl").value(link));
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.practiceUrl").value(link));
        mvc.perform(get("/leaderboard/7").param("timePoint", "1759316400000"))
                .andExpect(jsonPath("$.data.practiceUrl").value(link));
        mvc.perform(get("/leaderboard/info/" + sibling)).andExpect(jsonPath("$.data.practiceUrl").isEmpty());

        settings.remove("practiceUrl");
        updateBoardConfig(settings).andExpect(jsonPath("$.code").value(200));
        updateBoardConfig(Map.of("boardId", 7, "configSection", "resolver", "practiceUrl", ""))
                .andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/leaderboard/info/7")).andExpect(jsonPath("$.data.practiceUrl").value(link));

        settings.put("practiceUrl", "  ");
        updateBoardConfig(settings).andExpect(jsonPath("$.code").value(200));
        assertThat(jdbc.queryForObject("SELECT practice_url FROM external_board WHERE board_id=7", String.class)).isNull();
        mvc.perform(get("/leaderboard/admin/config/7")).andExpect(jsonPath("$.data.practiceUrl").isEmpty());
        mvc.perform(get("/leaderboard/info/7")).andExpect(jsonPath("$.data.practiceUrl").isEmpty());
        mvc.perform(get("/leaderboard/7")).andExpect(jsonPath("$.data.practiceUrl").doesNotExist());
    }

    @Test
    @ResourceLock(Resources.TIME_ZONE)
    void replayComparesEpochMillisToTheShanghaiContestTimeAcrossPublicViews() throws Exception {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            open(7L, "UTC 回放测试");
            pushProblem(7L, "A");
            push(7L, "account-a", "Accepted", "code");
            long submitted = Instant.parse("2025-10-01T03:00:00.123Z").toEpochMilli();
            mvc.perform(get("/leaderboard/7").param("timePoint", Long.toString(submitted)))
                    .andExpect(jsonPath("$.data.status").value("RUNNING"));
            for (long cutoff : List.of(submitted - 1, submitted)) {
                int expected = cutoff < submitted ? 0 : 1;
                mvc.perform(get("/leaderboard/7/stats").param("timePoint", Long.toString(cutoff)))
                        .andExpect(jsonPath("$.data.totalSubmissions").value(expected));
                mvc.perform(get("/leaderboard/submissions/7").param("timePoint", Long.toString(cutoff)))
                        .andExpect(jsonPath("$.data.total").value(expected));
            }
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test void invalidPracticeLinksAreRejectedWithoutSavingTheBoard() throws Exception {
        var settings = new HashMap<String, Object>(Map.of("boardId", 7, "name", "历史榜", "configSection", "board",
                "practiceUrl", "http://contest.example.org/contest/42"));
        updateBoardConfig(settings).andExpect(jsonPath("$.code").value(200));

        settings.put("name", "不应保存的名称");
        for (String invalid : List.of("javascript:alert(1)", "//contest.example.org/contest/42",
                "https://", "https://user@contest.example.org/contest/42", "https://contest.example.org:65536/",
                "https://contest.example.org/" + "x".repeat(2048))) {
            settings.put("practiceUrl", invalid);
            updateBoardConfig(settings).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/leaderboard/admin/config/7"))
                .andExpect(jsonPath("$.data.name").value("历史榜"))
                .andExpect(jsonPath("$.data.practiceUrl").value("http://contest.example.org/contest/42"));
    }

    @Test void renameAndDeletePreserveOtherBoardsAndParentSignups() throws Exception {
        long second = create("待改名");
        pushProblem(7L,"原题"); pushProblem(second,"新题");
        push(7L,"account-a","Accepted","old"); push(second,"account-a","Accepted","new");
        open(second, "新外榜名称");
        mvc.perform(get("/leaderboard/list")).andExpect(jsonPath("$.data.length()").value(1))
            .andExpect(jsonPath("$.data[0].name").value("新外榜名称")).andExpect(jsonPath("$.data[0].eventName").value("比赛甲"));
        mvc.perform(get("/leaderboard/" + second)).andExpect(jsonPath("$.data.title").value("比赛甲"))
            .andExpect(jsonPath("$.data.sessionName").value("新外榜名称"));
        mvc.perform(delete("/leaderboard/admin/boards/" + second)).andExpect(jsonPath("$.code").value(200));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event_problem WHERE board_id=?", Integer.class, second)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record WHERE board_id=?", Integer.class, second)).isZero();
        assertThat(jdbc.queryForObject("SELECT code_content FROM submit_record WHERE board_id=7", String.class)).isEqualTo("old");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM signup_personal WHERE event_id=7", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event", Integer.class)).isEqualTo(2);
        mvc.perform(get("/leaderboard/" + second)).andExpect(status().isNotFound());
        mvc.perform(post("/external/board/" + second + "/problems").contentType("application/json")
            .content("{\"api_key\":\"test-key\",\"problems\":[{\"display_id\":\"A\",\"title\":\"deleted\"}]}"))
            .andExpect(jsonPath("$.code").value(500));
    }

    @Test void accountsStillResolveAgainstParentCompetitionAndClosedBoardsHideCode() throws Exception {
        long second = create("关闭榜"); pushProblem(second, "A");
        push(second, "other-event", "Accepted", "wrong-event");
        push(second, "pending-account", "Accepted", "pending");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record", Integer.class)).isZero();
        push(second, "account-a", "Accepted", "private-code");
        long submission = jdbc.queryForObject("SELECT submit_record_id FROM submit_record", Long.class);
        mvc.perform(get("/leaderboard/submission/" + submission + "/code")).andExpect(status().isForbidden());
        open(second, "开放榜");
        mvc.perform(get("/leaderboard/submission/" + submission + "/code")).andExpect(jsonPath("$.data.content").value("private-code"));
    }

    @Test void publicBoardListShowsNearestUpcomingFirstAndEndedByActualTime() {
        var now = java.time.LocalDateTime.now(CONTEST_ZONE);
        insertPublicBoard(201, "即将最近", now.plusHours(1), now.plusHours(2));
        insertPublicBoard(202, "即将较晚", now.plusHours(3), now.plusHours(4));
        insertPublicBoard(203, "进行中", now.minusHours(1), now.plusHours(1));
        insertPublicBoard(204, "最近结束", now.minusHours(3), now.minusHours(1));
        insertPublicBoard(205, "更早结束", now.minusHours(5), now.minusHours(3));
        insertPublicBoard(206, "仅后台可见", now.plusHours(2), now.plusHours(3));
        jdbc.update("UPDATE external_board SET is_external_open=false, actual_start_time=NULL WHERE board_id=206");

        assertThat(service.listBoards(null, true, null))
                .extracting(board -> board.getEventName())
                .containsExactly("即将最近", "即将较晚", "进行中", "最近结束", "更早结束");
        assertThat(service.listBoards(null, false, null))
                .filteredOn(board -> board.getBoardId() >= 201)
                .extracting(board -> board.getEventName())
                .containsExactly("即将最近", "仅后台可见", "即将较晚", "进行中", "最近结束", "更早结束");
    }

    @Test void bothAdminListsExposeTheEffectiveRatingPolicyAndKeepTheParentAndBoardRostersDistinct() throws Exception {
        jdbc.update("UPDATE event SET name='春季热身赛' WHERE event_id=7");
        jdbc.update("UPDATE external_board SET is_external_open=true WHERE board_id=7");
        jdbc.update("""
                INSERT INTO external_board(board_id,event_id,name,type,is_team,is_external_open,rating_enabled)
                VALUES (51,7,'正式场',null,null,true,true),(52,null,'独立练习赛','XCPC',0,true,false),
                       (53,null,'独立正式赛','XCPC',0,true,null),(54,42,'正式场',null,null,true,null)
                """);
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=42");
        jdbc.update("INSERT INTO signup_team(signup_id,event_id,status) VALUES(41,42,'approved'),(42,42,'approved')");
        jdbc.update("INSERT INTO external_board_participant(board_id,name,organization) VALUES(53,'A','大学'),(51,'B','大学')");
        for (String path : List.of("/leaderboard/admin/boards","/leaderboard/admin/event/7/boards")) {
            var response = json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
            var indexed = new java.util.HashMap<Long, com.fasterxml.jackson.databind.JsonNode>();
            response.path("data").forEach(row -> indexed.put(row.path("boardId").asLong(),row));
            assertThat(indexed.get(7L).get("ratingEnabled").asBoolean()).isFalse();
            assertThat(indexed.get(7L).get("ratingEnabledOverride").isNull()).isTrue();
            assertThat(indexed.get(7L).get("signupCount").asLong()).isOne();
            assertThat(indexed.get(51L).get("ratingEnabled").asBoolean()).isTrue();
            assertThat(indexed.get(51L).get("ratingEnabledOverride").asBoolean()).isTrue();
            assertThat(indexed.get(51L).get("signupCount").asLong()).isEqualTo(2);
            if (path.endsWith("/event/7/boards")) assertThat(indexed).containsOnlyKeys(7L,51L);
            else {
                assertThat(indexed.get(52L).get("ratingEnabledOverride").isBoolean()).isTrue();
                assertThat(indexed.get(52L).get("ratingEnabledOverride").asBoolean()).isFalse();
                assertThat(indexed.get(52L).get("ratingEnabled").asBoolean()).isFalse();
                assertThat(indexed.get(53L).get("ratingEnabled").asBoolean()).isTrue();
                assertThat(indexed.get(53L).get("signupCount").asLong()).isOne();
                assertThat(indexed.get(54L).get("signupCount").asLong()).isEqualTo(2);
            }
        }
        mvc.perform(get("/leaderboard/info/7"))
                .andExpect(jsonPath("$.data.ratingEnabled").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.ratingEnabledOverride").doesNotHaveJsonPath());
    }

    private void insertPublicBoard(long boardId, String name, java.time.LocalDateTime start, java.time.LocalDateTime end) {
        jdbc.update("""
                INSERT INTO event(event_id,name,type,is_team,event_start,event_end,status,is_external_open)
                VALUES (?,?,'XCPC',0,?,?,1,true)
                """, boardId, name, java.sql.Timestamp.valueOf(start), java.sql.Timestamp.valueOf(end));
        jdbc.update("""
                INSERT INTO external_board(board_id,event_id,name,is_external_open,actual_start_time,actual_end_time)
                VALUES (?,?,?,true,?,?)
                """, boardId, boardId, name, java.sql.Timestamp.valueOf(start), java.sql.Timestamp.valueOf(end));
    }

    @Test void teamAndMemberAccountsBothResolveAgainstTheParentEvent() throws Exception {
        jdbc.update("UPDATE event SET is_team=1 WHERE event_id=7");
        jdbc.update("INSERT INTO signup_team(signup_id,event_id,team_name,status,contest_account,is_ranking,type) VALUES(91,7,'队伍','approved','team-a',1,'official')");
        jdbc.update("INSERT INTO signup_team_detail(detail_id,signup_team_id,user_id,member_order,contest_account) VALUES(1,91,9,1,'member-a')");
        long second = create("团队榜"); pushProblem(second, "A");
        push(second,"team-a","Accepted","team-code");
        assertThat(jdbc.queryForObject("SELECT signup_team_id FROM submit_record", Long.class)).isEqualTo(91L);
        push(second,"member-a","Accepted","member-code");
        assertThat(jdbc.queryForObject("SELECT user_id FROM submit_record", Long.class)).isEqualTo(9L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record", Integer.class)).isEqualTo(1);
    }

    @Test void apiKeysStillRequireBoardPermissionAndNamesAreValidated() throws Exception {
        jdbc.update("UPDATE external_app SET external_board_enabled=false");
        mvc.perform(post("/external/board/7/problems").contentType("application/json")
            .content("{\"api_key\":\"test-key\",\"problems\":[{\"display_id\":\"A\",\"title\":\"blocked\"}]}"))
            .andExpect(jsonPath("$.code").value(403));
        createBoard(creationPayload("   "))
            .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_board", Integer.class)).isEqualTo(1);
    }

    @Test void creationRejectsEachMissingXcpcTimeWithoutInsertingABoard() throws Exception {
        for (String field : List.of("actualStartTime", "actualEndTime", "freezeTime")) {
            var payload = creationPayload("不完整外榜");
            payload.remove(field);
            createBoard(payload).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_board", Integer.class)).isEqualTo(1);
    }

    @Test void creationRequiresAnAcademicSeasonAndConfigurationCanReassignIt() throws Exception {
        var payload = creationPayload("赛季选择");
        payload.remove("season");
        createBoard(payload).andExpect(status().isBadRequest());
        for (String invalid : List.of(" ", "latest", "2025-2026-1", "2025-2027")) {
            payload.put("season", invalid);
            createBoard(payload).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_board", Integer.class)).isEqualTo(1);

        payload.put("season", "2024-2025");
        var created = createBoard(payload).andExpect(jsonPath("$.data.season").value("2024-2025")).andReturn();
        long boardId = json.readTree(created.getResponse().getContentAsString()).path("data").path("boardId").asLong();
        ExternalBoardConfigDTO config = service.getConfig(boardId);
        config.setConfigSection("board");
        config.setSeason("2025-2026");
        service.updateConfig(config);
        assertThat(service.getConfig(boardId).getSeason()).isEqualTo("2025-2026");
        config.setSeason(null);
        service.updateConfig(config);
        assertThat(service.getConfig(boardId).getSeason()).isEqualTo("2025-2026");

        mvc.perform(get("/leaderboard/admin/seasons"))
                .andExpect(jsonPath("$.data.currentSeason").isString())
                .andExpect(jsonPath("$.data.seasons", org.hamcrest.Matchers.hasItems("2024-2025", "2025-2026")));
    }

    @Test void publicSeasonAndKeywordFiltersRunBeforePaginationAndHideClosedSeasons() throws Exception {
        var start = java.time.LocalDateTime.now(CONTEST_ZONE).minusYears(2);
        insertPublicBoard(20, "本赛季春季训练", start.plusMonths(4), start.plusMonths(4).plusHours(3));
        insertPublicBoard(21, "本赛季秋季训练", start, start.plusHours(3));
        insertPublicBoard(22, "旧赛季训练", start.minusYears(1), start.minusYears(1).plusHours(3));
        insertPublicBoard(23, "关闭报名赛事的外榜", start.plusYears(70), start.plusYears(70).plusHours(3));
        jdbc.update("UPDATE external_board SET season='2024-2025',name='决赛场次' WHERE board_id=22");
        jdbc.update("UPDATE external_board SET season='2095-2096' WHERE board_id=23");
        jdbc.update("UPDATE event SET status=0 WHERE event_id=23");

        mvc.perform(get("/leaderboard/list/page").param("pageSize", "1"))
                .andExpect(jsonPath("$.data.season").value("latest"))
                .andExpect(jsonPath("$.data.resolvedSeason").value("2025-2026"))
                .andExpect(jsonPath("$.data.seasons.length()").value(2))
                .andExpect(jsonPath("$.data.seasons[1]").value("2024-2025"))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.boards[0].boardId").value(20));
        mvc.perform(get("/leaderboard/list/page").param("page", "2").param("pageSize", "1"))
                .andExpect(jsonPath("$.data.boards[0].boardId").value(21));
        mvc.perform(get("/leaderboard/list/page").param("keyword", "旧赛季"))
                .andExpect(jsonPath("$.data.resolvedSeason").value("2025-2026"))
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/leaderboard/list/page").param("season", "all").param("keyword", "旧赛季"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.boards[0].season").value("2024-2025"));
        mvc.perform(get("/leaderboard/list/page").param("season", "2024-2025"))
                .andExpect(jsonPath("$.data.boards[0].boardId").value(22));
        mvc.perform(get("/leaderboard/list/page").param("season", "all").param("keyword", "旧赛季训练 - 决赛场次"))
                .andExpect(jsonPath("$.data.boards[0].boardId").value(22));
        mvc.perform(get("/leaderboard/list/page").param("season", "2024-2025-2"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/leaderboard/list/page").param("pageSize", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/leaderboard/list")).andExpect(jsonPath("$.data.length()").value(3));
    }

    @Test void creationRejectsMalformedDatesAndInvalidTimeOrder() throws Exception {
        var payload = creationPayload("时间无效的外榜");
        payload.put("actualEndTime", payload.get("actualStartTime"));
        createBoard(payload).andExpect(status().isBadRequest());
        payload.put("actualEndTime", "2025-10-01 15:00:00");
        for (String freeze : List.of("2025-10-01 09:59:59", "2025-10-01 15:00:01")) {
            payload.put("freezeTime", freeze);
            createBoard(payload).andExpect(status().isBadRequest());
        }
        payload.put("actualStartTime", "2025-09-31 10:00:00");
        payload.put("freezeTime", "2025-10-01 14:00:00");
        createBoard(payload).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM external_board", Integer.class)).isEqualTo(1);
    }

    @Test void creationPersistsSubmittedTimesAndOnlyXcpcRequiresFreezeTime() throws Exception {
        var payload = creationPayload("时间独立的外榜");
        payload.put("actualStartTime", "2025-10-02 10:00:00");
        payload.put("actualEndTime", "2025-10-02 13:00:00");
        payload.put("freezeTime", "2025-10-02 12:00:00");
        createBoard(payload).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.actualStartTime").value("2025-10-02 10:00:00"))
                .andExpect(jsonPath("$.data.actualEndTime").value("2025-10-02 13:00:00"))
                .andExpect(jsonPath("$.data.freezeTime").value("2025-10-02 12:00:00"));
        assertThat(jdbc.queryForMap("SELECT actual_start_time, actual_end_time, freeze_time FROM external_board WHERE name = ?", payload.get("name")))
                .containsEntry("actual_start_time", Timestamp.valueOf("2025-10-02 10:00:00"))
                .containsEntry("actual_end_time", Timestamp.valueOf("2025-10-02 13:00:00"))
                .containsEntry("freeze_time", Timestamp.valueOf("2025-10-02 12:00:00"));

        payload.remove("freezeTime");
        payload.put("eventId", 42);
        for (String type : List.of("GPLT", "LANQIAO")) {
            jdbc.update("UPDATE event SET type = ? WHERE event_id = 42", type);
            payload.put("name", type + "外榜");
            createBoard(payload).andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.freezeTime").isEmpty());
            assertThat(jdbc.queryForObject("SELECT freeze_time FROM external_board WHERE name = ?", Timestamp.class, payload.get("name"))).isNull();
        }
    }

    @Test void globalWorkspaceListsLinkedAndStandaloneBoardsWithoutCreatingRegistrationEvents() throws Exception {
        var payload = creationPayload("自主命名的邀请赛");
        payload.remove("eventId");
        payload.put("type", "XCPC");
        payload.put("isTeam", 0);
        payload.put("practiceUrl", "https://practice.example.org/contest/42");
        int eventCount = jdbc.queryForObject("SELECT count(*) FROM event", Integer.class);
        var result = createBoard(payload).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.eventId").isEmpty())
                .andExpect(jsonPath("$.data.type").value("XCPC"))
                .andExpect(jsonPath("$.data.isTeam").value(0))
                .andExpect(jsonPath("$.data.practiceUrl").value(payload.get("practiceUrl")))
                .andReturn();
        long boardId = json.readTree(result.getResponse().getContentAsString()).path("data").path("boardId").asLong();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM event", Integer.class)).isEqualTo(eventCount);
        mvc.perform(get("/leaderboard/admin/boards"))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].boardId").value(boardId))
                .andExpect(jsonPath("$.data[0].eventName").isEmpty())
                .andExpect(jsonPath("$.data[0].signupCount").value(0))
                .andExpect(jsonPath("$.data[1].eventId").value(7));
        mvc.perform(get("/leaderboard/admin/event/7/boards")).andExpect(jsonPath("$.data.length()").value(1));

        open(boardId, "自主命名的邀请赛");
        mvc.perform(get("/leaderboard/" + boardId))
                .andExpect(jsonPath("$.data.title").value("自主命名的邀请赛"))
                .andExpect(jsonPath("$.data.sessionName").isEmpty())
                .andExpect(jsonPath("$.data.practiceUrl").value(payload.get("practiceUrl")));
        var linked = creationPayload("决赛场次");
        linked.put("type", "LANQIAO");
        linked.put("isTeam", 1);
        createBoard(linked).andExpect(jsonPath("$.data.type").value("XCPC"))
                .andExpect(jsonPath("$.data.eventId").value(7))
                .andExpect(jsonPath("$.data.name").value("决赛场次"));
    }

    @Test void standaloneBoardFormatsCanImportRostersAndScoreTheirOwnSubmissions() throws Exception {
        for (String type : List.of("XCPC", "GPLT", "LANQIAO")) {
            String name = type + "独立外榜";
            boolean team = "GPLT".equals(type);
            var payload = creationPayload(name);
            payload.remove("eventId");
            payload.put("type", type);
            payload.put("isTeam", team ? 1 : 0);
            if (!"XCPC".equals(type)) payload.remove("freezeTime");
            var created = createBoard(payload).andExpect(jsonPath("$.code").value(200)).andReturn();
            long boardId = json.readTree(created.getResponse().getContentAsString()).path("data").path("boardId").asLong();
            String rosterType = team ? "team" : "individual";
            mvc.perform(get("/leaderboard/admin/" + boardId + "/roster/template").param("type", rosterType))
                    .andExpect(status().isOk());
            if (team) {
                roster.importRoster(boardId, rosterType, workbook(
                        List.of("队名", "学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名"),
                        List.of("导入队伍", "外地大学", "source-1", "001", "导入选手", "长风破浪", "是")));
            } else {
                String group = "XCPC".equals(type) ? "正式队伍" : "Python程序设计";
                roster.importRoster(boardId, rosterType, workbook(
                        List.of("学校或学院", "竞赛账号", "学号", "姓名", "参赛组别", "是否参与排名"),
                        List.of("外地大学", "source-1", "001", "导入选手", group, "是")));
            }
            open(boardId, name);
            pushProblem(boardId, "独立试题");
            push(boardId, "source-1", "Accepted", "example");
            mvc.perform(get("/leaderboard/" + boardId)).andExpect(jsonPath("$.data.title").value(name))
                    .andExpect(jsonPath("$.data.rows[0].name").value(team ? "导入队伍" : "导入选手"));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM submit_record WHERE board_id=? AND event_id IS NULL AND external_participant_id IS NOT NULL",
                    Integer.class, boardId)).isEqualTo(1);
        }
    }

    private long create(String name) throws Exception {
        var result = createBoard(creationPayload(name))
            .andExpect(jsonPath("$.code").value(200)).andReturn();
        long boardId = json.readTree(result.getResponse().getContentAsString()).path("data").path("boardId").asLong();
        assertThat(boardId).isNotEqualTo(7L);
        return boardId;
    }

    private Map<String, Object> creationPayload(String name) {
        return new HashMap<>(Map.of("eventId", 7, "name", name, "season", "2025-2026",
                "actualStartTime", "2025-10-01 10:00:00", "actualEndTime", "2025-10-01 15:00:00",
                "freezeTime", "2025-10-01 14:00:00"));
    }

    private org.springframework.test.web.servlet.ResultActions createBoard(Map<String, Object> payload) throws Exception {
        return mvc.perform(post("/leaderboard/admin/boards").contentType("application/json")
                .content(json.writeValueAsString(payload)));
    }
    private org.springframework.test.web.servlet.ResultActions updateBoardConfig(Map<String, Object> payload) throws Exception {
        return mvc.perform(post("/leaderboard/admin/config/update").contentType("application/json")
                .content(json.writeValueAsString(payload)));
    }
    private void open(long boardId, String name) {
        ExternalBoardConfigDTO dto = service.getConfig(boardId);
        dto.setName(name); dto.setExternalOpen(true); dto.setUnfrozen(true);
        service.updateConfig(dto);
    }
    private void pushProblem(long boardId, String title) throws Exception {
        mvc.perform(post("/external/board/"+boardId+"/problems").contentType("application/json")
            .content(json.writeValueAsString(Map.of("api_key","test-key","problems",List.of(Map.of("display_id","A","title",title,"score",100,"time_limit",1000,"memory_limit",512))))))
            .andExpect(jsonPath("$.code").value(200));
    }
    private void push(long boardId, String account, String verdict, String code) throws Exception {
        mvc.perform(post("/external/board/"+boardId+"/submissions").contentType("application/json")
            .content(json.writeValueAsString(Map.of("api_key","test-key","submissions",List.of(Map.of(
                "username",account,"problem","A","status",verdict,"score",100,"code",code,"language","cpp",
                "runtime","12 ms","memory","34 KB","rid","same-rid","submit_time","2025-10-01 11:00:00.123"))))))
            .andExpect(jsonPath("$.code").value(200));
    }

    @Configuration
    @Import({ExternalBoardRosterService.class, ExternalBoardAwardGroupService.class, BoardBalloonService.class,
            com.cwnupaa.backend.service.BoardAdmissionTicketService.class})
    @EnableTransactionManagement(proxyTargetClass = true)
    @MapperScan("com.cwnupaa.backend.mapper")
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource("jdbc:h2:mem:multiple_boards;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource datasource) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(datasource);
            var plugin = new MybatisPlusInterceptor(); plugin.addInnerInterceptor(new PaginationInnerInterceptor(DbType.H2));
            factory.setPlugins(plugin); return factory.getObject();
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource datasource) { return new JdbcTemplate(datasource); }
        @Bean NamedParameterJdbcTemplate namedJdbc(JdbcTemplate jdbc) { return new NamedParameterJdbcTemplate(jdbc); }
        @Bean PlatformTransactionManager transactions(DataSource datasource) { return new DataSourceTransactionManager(datasource); }
        @Bean com.cwnupaa.backend.service.ResolverEngineService resolverEngineService() { return new com.cwnupaa.backend.service.ResolverEngineService(); }
        @Bean ExternalBoardService boardService() { return new ExternalBoardService(); }
        @Bean ExternalBoardController boardController() { return new ExternalBoardController(); }
        @Bean ExternalSubmitController submitController() { return new ExternalSubmitController(); }
    }
}
