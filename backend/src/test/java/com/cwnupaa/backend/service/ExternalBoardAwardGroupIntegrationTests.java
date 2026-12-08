package com.cwnupaa.backend.service;

import com.cwnupaa.backend.controller.ExternalBoardAwardGroupController;
import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.mapper.ExternalBoardMapper;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.AwardOptions;
import com.cwnupaa.backend.service.ExternalBoardAwardGroupService.GroupRequest;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig(ExternalBoardAwardGroupIntegrationTests.Config.class)
class ExternalBoardAwardGroupIntegrationTests {
    @Autowired JdbcTemplate jdbc;
    @Autowired ExternalBoardAwardGroupService service;
    @Autowired ExternalBoardMapper boards;
    @Autowired ExternalBoardRosterService roster;
    MockMvc mvc;

    @BeforeEach
    void setUp() throws IOException {
        reset(boards, roster);
        mvc = MockMvcBuilders.standaloneSetup(new ExternalBoardAwardGroupController(service)).build();
        jdbc.execute("DROP ALL OBJECTS");
        jdbc.execute("""
                CREATE TABLE external_board (board_id BIGINT PRIMARY KEY, event_id BIGINT);
                CREATE TABLE event (event_id BIGINT PRIMARY KEY, is_team INTEGER);
                CREATE TABLE signup_team (signup_id BIGINT PRIMARY KEY, event_id BIGINT, status VARCHAR);
                CREATE TABLE signup_team_detail (signup_team_id BIGINT, user_id BIGINT);
                CREATE TABLE signup_personal (event_id BIGINT, user_id BIGINT, status VARCHAR);
                CREATE TABLE users (user_id BIGINT PRIMARY KEY, number_id VARCHAR, real_name VARCHAR, major_id BIGINT);
                CREATE TABLE major (major_id BIGINT PRIMARY KEY, school_id BIGINT);
                CREATE TABLE school (school_id BIGINT PRIMARY KEY, school_name VARCHAR, university_id BIGINT);
                CREATE TABLE university (university_id BIGINT PRIMARY KEY, university_name VARCHAR);
                CREATE TABLE external_board_participant (participant_id BIGINT PRIMARY KEY);
                CREATE TABLE external_board_participant_member (participant_id BIGINT, member_id BIGINT, UNIQUE(participant_id, member_id));
                CREATE TABLE submit_record (external_participant_id BIGINT, external_member_id BIGINT);
                INSERT INTO event VALUES (1, 1), (2, 0);
                INSERT INTO external_board VALUES (10, 1), (11, 1), (12, 2);
                INSERT INTO signup_team VALUES (31, 1, 'approved'), (32, 1, 'pending');
                INSERT INTO signup_team_detail VALUES (31, 41), (31, 42), (32, 43);
                INSERT INTO signup_personal VALUES (2, 41, 'approved'), (2, 43, 'pending');
                INSERT INTO users VALUES (41, '001', '张一', 1), (42, '002', '李二', 1), (43, '003', '未审核', 1);
                INSERT INTO major VALUES (1, 1), (2, 2);
                INSERT INTO school VALUES (1, '甲学院', 1), (2, '乙学院', 2);
                INSERT INTO university VALUES (1, '甲大学'), (2, '乙大学');
                """);
        Path migration = Path.of("../SQL/migration_external_board_award_groups.sql");
        if (!Files.isRegularFile(migration)) migration = Path.of("SQL/migration_external_board_award_groups.sql");
        String sql = Files.readString(migration);
        jdbc.execute(sql);
        jdbc.execute(sql);
        Path eligibilityMigration = migration.resolveSibling("migration_external_board_roster_management.sql");
        String eligibilitySql = Files.readString(eligibilityMigration);
        jdbc.execute(eligibilitySql);
        jdbc.execute(eligibilitySql);
        mockBoard(10L, 1L);
        mockBoard(11L, 1L);
        mockBoard(12L, 2L);
        when(roster.listAwardMembers(10L)).thenReturn(List.of(
                new ExternalBoardRosterService.AwardMember("001", "王三", -50L, -70L, "外校A"),
                new ExternalBoardRosterService.AwardMember("004", "王四", -50L, -71L, "外校A")));
        when(roster.listAwardMembers(12L)).thenReturn(List.of(
                new ExternalBoardRosterService.AwardMember("005", "王五", -51L, -51L, "外校B")));
    }

    @Test
    void standaloneAwardWorkbookIncludesOnlyItsImportedRosterInBothScopes() throws Exception {
        jdbc.update("INSERT INTO external_board (board_id, event_id) VALUES (13, NULL)");
        mockBoard(13L, null);
        when(roster.listAwardMembers(13L)).thenReturn(List.of(
                new ExternalBoardRosterService.AwardMember("008", "外部参赛者", -60L, -80L, "外部学校")));
        var group = service.create(13L, config("独立榜评奖", 1));

        assertThatThrownBy(() -> service.replaceMembers(13L, group.id(), workbook(13L, "甲大学", "001", "张一", "是")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("没有匹配");
        service.replaceMembers(13L, group.id(), workbook(13L, "外部学校", "008", "外部参赛者", "是"));
        assertThat(service.listPublic(13L, "team").getFirst().rankingParticipantIds()).containsExactly(-60L);
        assertThat(service.listPublic(13L, "personal").getFirst().rankingParticipantIds()).containsExactly(-80L);
    }

    @Test
    void editsOnlyTheRequestedGroupAndRejectsParticipantsFromAnotherBoard() throws Exception {
        var group = service.create(10L, config("编辑名单", 1));
        var overlapping = service.create(10L, config("重叠组别", 1));
        service.replaceMembers(10L, group.id(), workbook(10L, "甲大学", "001", "张一", "否"));
        service.replaceMembers(10L, overlapping.id(), workbook(10L, "甲大学", "001", "张一", ""));
        String path = "/leaderboard/admin/10/award-groups/" + group.id() + "/members";

        mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.participantId==31)].members[*].name", org.hamcrest.Matchers.hasItems("张一", "李二")))
                .andExpect(jsonPath("$.data[?(@.participantId==-50)].members[*].numberId", org.hamcrest.Matchers.hasItems("001", "004")));
        mvc.perform(post(path).contentType("application/json").content("{\"add\":[-51],\"remove\":[31]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).contentType("application/json").header("Sec-Fetch-Site", "cross-site")
                        .content("{\"remove\":[31]}"))
                .andExpect(status().isForbidden());
        assertThat(service.listPublic(10L, "team").getFirst().participantIds()).containsExactly(31L);

        mvc.perform(post(path).contentType("application/json").content("{\"add\":[31,-50],\"isRanking\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.participantCount").value(2));
        var edited = service.listPublic(10L, "team").getFirst();
        assertThat(edited.rankingParticipantIds()).containsExactly(-50L);
        mvc.perform(post(path).contentType("application/json").content("{\"remove\":[31]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.participantCount").value(1));
        var afterRemoval = service.listPublic(10L, "team");
        assertThat(afterRemoval.getFirst().participantIds()).containsExactly(-50L);
        assertThat(afterRemoval.getLast().participantIds()).containsExactly(31L);
        mvc.perform(get("/leaderboard/admin/11/award-groups/{groupId}/members", group.id()))
                .andExpect(status().isNotFound());
    }

    @Test
    void importsRegisteredAndExternalTeamMembersAndAllowsOverlappingGroups() throws Exception {
        var league = service.create(10L, config("联赛奖项", 3));
        var school = service.create(10L, config("校内奖项", 1));
        service.create(11L, config("联赛奖项", 2));
        var saved = service.replaceMembers(10L, league.id(), workbook(10L,
                "甲大学", "001", "张一", "", "甲大学", "002", "李二", "", "外校A", "001", "王三", ""));
        assertThat(saved.participantCount()).isEqualTo(2);
        service.replaceMembers(10L, school.id(), workbook(10L, "甲大学", "002", "李二", ""));
        var groups = service.listPublic(10L, "team");
        assertThat(groups).hasSize(2);
        assertThat(groups.getFirst().participantIds()).containsExactlyInAnyOrder(31L, -50L);
        assertThat(groups.getFirst().rankingParticipantIds()).containsExactlyInAnyOrder(31L, -50L);
        assertThat(groups.getFirst().gold()).isEqualTo(3);
        assertThat(groups.getLast().participantIds()).containsExactly(31L);
        assertThat(groups.getLast().gold()).isEqualTo(1);
        assertThat(service.listPublic(10L, "personal").getFirst().participantIds()).containsExactlyInAnyOrder(41L, 42L, -70L, -71L);
        assertThat(service.listPublic(11L, "team").getFirst().participantIds()).isEmpty();
        var options = new AwardOptions(false, true, true, true, true, true);
        var updated = service.update(10L, league.id(), new GroupRequest("区域联赛奖项", BigDecimal.valueOf(4),
                BigDecimal.ZERO, BigDecimal.ZERO, options));
        assertThat(updated.name()).isEqualTo("区域联赛奖项");
        assertThat(updated.participantCount()).isEqualTo(2);
        assertThat(service.listPublic(10L, "team").getFirst().awards()).isEqualTo(options);
        assertThat(service.listPublic(10L, "team").getLast().awards()).isEqualTo(AwardOptions.DEFAULT);
        assertThatThrownBy(() -> service.delete(11L, league.id())).isInstanceOf(ResponseStatusException.class);
        service.delete(10L, league.id());
        assertThat(service.list(10L)).singleElement().satisfies(remaining -> {
            assertThat(remaining.id()).isEqualTo(school.id());
            assertThat(remaining.participantCount()).isEqualTo(1);
        });
    }

    @Test
    void membershipEligibilityIsIndependentAcrossGroupsAndExpandsToPersonalScope() throws Exception {
        var first = service.create(10L, config("校内奖项", 1));
        var second = service.create(10L, config("区域奖项", 1));
        service.replaceMembers(10L, first.id(), workbook(10L,
                "甲大学", "001", "张一", "否", "甲大学", "002", "李二", "否", "外校A", "001", "王三", "是"));
        service.replaceMembers(10L, second.id(), workbook(10L,
                "甲大学", "001", "张一", "是", "外校A", "001", "王三", "否"));
        var groups = service.listPublic(10L, "team");
        assertThat(groups.getFirst().participantIds()).containsExactlyInAnyOrder(31L, -50L);
        assertThat(groups.getFirst().rankingParticipantIds()).containsExactly(-50L);
        assertThat(groups.getLast().participantIds()).containsExactlyInAnyOrder(31L, -50L);
        assertThat(groups.getLast().rankingParticipantIds()).containsExactly(31L);
        var personalGroups = service.listPublic(10L, "personal");
        assertThat(personalGroups.getFirst().participantIds()).containsExactlyInAnyOrder(41L, 42L, -70L, -71L);
        assertThat(personalGroups.getFirst().rankingParticipantIds()).containsExactlyInAnyOrder(-70L, -71L);
        assertThat(personalGroups.getLast().rankingParticipantIds()).containsExactlyInAnyOrder(41L, 42L);
        assertThat(service.list(10L)).allSatisfy(group -> assertThat(group.participantCount()).isEqualTo(2));
    }

    @Test
    void schoolIsRequiredAndMissingEligibilityDefaultsToParticipating() throws Exception {
        var group = service.create(10L, config("必填学校", 1));
        service.replaceMembers(10L, group.id(), workbook(10L, "外校A", "001", "王三", "否"));
        try (var source = new ByteArrayInputStream(workbook(10L, "外校A", "001", "更新姓名", "").getBytes());
             var workbook = new XSSFWorkbook(source);
             var output = new ByteArrayOutputStream()) {
            var sheet = workbook.getSheetAt(0);
            var header = sheet.getRow(0);
            assertThat(header.getCell(0).getStringCellValue()).isEqualTo("学校");
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("学号");
            assertThat(header.getCell(2).getStringCellValue()).isEqualTo("姓名");
            assertThat(header.getCell(3).getStringCellValue()).isEqualTo("是否参与组别评奖");
            sheet.getRow(0).removeCell(sheet.getRow(0).getCell(3));
            sheet.getRow(1).removeCell(sheet.getRow(1).getCell(3));
            workbook.write(output);
            service.replaceMembers(10L, group.id(), new MockMultipartFile("file", "without-eligibility.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", output.toByteArray()));
        }
        assertThat(service.listPublic(10L, "team").getFirst().rankingParticipantIds()).containsExactly(-50L);
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "", "001", "王三", "是")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("学校和学号均不能为空")));
        byte[] legacyTemplate = ExternalBoardWorkbook.template("旧模板", List.of("学号", "姓名"), java.util.Set.of(0, 1));
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(new MockMultipartFile("file", "legacy.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", legacyTemplate)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("表头不匹配")));
        assertThat(service.listPublic(10L, "team").getFirst().rankingParticipantIds()).containsExactly(-50L);
    }

    @Test
    void matchingUsesSchoolAndNumberAcrossImportedOrganizationsAndIgnoresNames() throws Exception {
        var group = service.create(10L, config("跨校组别", 1));
        when(roster.listAwardMembers(10L)).thenReturn(List.of(
                new ExternalBoardRosterService.AwardMember("009", "同名同学", -50L, -70L, "甲学校"),
                new ExternalBoardRosterService.AwardMember("009", "同名同学", -51L, -72L, "乙学校")));
        service.replaceMembers(10L, group.id(), workbook(10L,
                "甲学校", "009", "错误姓名", "否", "乙学校", "009", "", "是"));
        var saved = service.listPublic(10L, "team").getFirst();
        assertThat(saved.participantIds()).containsExactlyInAnyOrder(-50L, -51L);
        assertThat(saved.rankingParticipantIds()).containsExactly(-51L);
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "不存在学校", "009", "同名同学", "是")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("没有匹配")));
        assertThat(service.listPublic(10L, "team").getFirst().rankingParticipantIds()).containsExactly(-51L);
    }

    @Test
    void officialSchoolMatchesUniversityOnlyAndNamesDoNotChangeIdentity() throws Exception {
        jdbc.update("INSERT INTO users VALUES (44, '001', '张一', 2)");
        jdbc.update("INSERT INTO signup_team VALUES (33, 1, 'approved')");
        jdbc.update("INSERT INTO signup_team_detail VALUES (33, 44)");
        var group = service.create(10L, config("跨校官方组别", 1));
        service.replaceMembers(10L, group.id(), workbook(10L,
                "甲大学", "001", "修改后的姓名", "否", "乙大学", "001", "", "是"));
        assertThat(service.listPublic(10L, "team").getFirst().participantIds()).containsExactlyInAnyOrder(31L, 33L);
        assertThat(service.listPublic(10L, "team").getFirst().rankingParticipantIds()).containsExactly(33L);
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "甲学院", "001", "张一", "是")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("没有匹配")));
        assertThat(service.listPublic(10L, "team").getFirst().rankingParticipantIds()).containsExactly(33L);
    }

    @Test
    void conflictingTeamEligibilityAndInvalidFlagsKeepExistingMembership() throws Exception {
        var group = service.create(10L, config("校内奖项", 1));
        service.replaceMembers(10L, group.id(), workbook(10L, "外校A", "001", "王三", "否"));
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "甲大学", "001", "张一", "是", "甲大学", "002", "李二", "否")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("第 3 行：同一队伍成员")));
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "甲大学", "001", "张一", "true")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("第 2 行：是否参与组别评奖只能填写是或否")));
        var saved = service.listPublic(10L, "team").getFirst();
        assertThat(saved.participantIds()).containsExactly(-50L);
        assertThat(saved.rankingParticipantIds()).isEmpty();
    }

    @Test
    void invalidUploadKeepsPreviousMembersAndReturnsRowReasons() throws Exception {
        var group = service.create(10L, config("校内奖项", 1));
        service.replaceMembers(10L, group.id(), workbook(10L, "外校A", "001", "王三", ""));
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "甲大学", "001", "张一", "", "甲大学", "003", "未审核", "",
                                "甲大学", "001", "不同姓名", "", "甲大学", "", "缺少学号", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("第 3 行：没有匹配")))
                .andExpect(jsonPath("$.msg", containsString("第 4 行：学校和学号与前面的行重复")))
                .andExpect(jsonPath("$.msg", containsString("第 5 行：学校和学号均不能为空")));
        assertThat(service.listPublic(10L, "team").getFirst().participantIds()).containsExactly(-50L);
        when(roster.listAwardMembers(10L)).thenReturn(List.of(
                new ExternalBoardRosterService.AwardMember("001", "不同姓名", -50L, -70L, "甲大学")));
        mvc.perform(multipart("/leaderboard/admin/10/award-groups/{groupId}/members", group.id())
                        .file(workbook(10L, "甲大学", "001", "张一", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("第 2 行：同一学校和学号匹配到多个参赛者")));
        assertThat(service.listPublic(10L, "team").getFirst().participantIds()).containsExactly(-50L);
    }

    @Test
    void matchesSoloEventRankUserIdsAndRejectsFractionalQuotas() throws Exception {
        var group = service.create(12L, config("校内奖项", 1));
        service.replaceMembers(12L, group.id(), workbook(12L,
                "甲大学", "001", "张一", "", "外校B", "005", "王五", ""));
        assertThat(service.listPublic(12L, "team").getFirst().participantIds()).containsExactlyInAnyOrder(41L, -51L);
        mvc.perform(post("/leaderboard/admin/12/award-groups").contentType("application/json")
                        .content("""
                                {"name":"新组别","gold":0.5,"silver":1,"bronze":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg", containsString("整数")));
    }

    private void mockBoard(long boardId, Long eventId) {
        ExternalBoard board = new ExternalBoard();
        board.setBoardId(boardId);
        board.setEventId(eventId);
        when(boards.selectById(boardId)).thenReturn(board);
        when(boards.lockById(boardId)).thenReturn(board);
    }

    private static GroupRequest config(String name, int gold) {
        return new GroupRequest(name, BigDecimal.valueOf(gold), BigDecimal.ZERO, BigDecimal.ZERO, null);
    }

    private MockMultipartFile workbook(long boardId, String... cells) throws IOException {
        try (var input = new ByteArrayInputStream(service.template(boardId));
             var workbook = new XSSFWorkbook(input);
             var output = new ByteArrayOutputStream()) {
            for (int c = 0; c < cells.length; c += 4) {
                var row = workbook.getSheetAt(0).createRow(c / 4 + 1);
                for (int column = 0; column < 4; column++) row.createCell(column).setCellValue(cells[c + column]);
            }
            workbook.write(output);
            return new MockMultipartFile("file", "groups.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    output.toByteArray());
        }
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:externalAwardGroups;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean ExternalBoardMapper boards() { return mock(ExternalBoardMapper.class); }
        @Bean BoardAdmissionTicketService boardTickets() { return mock(BoardAdmissionTicketService.class); }
        @Bean ExternalBoardRosterService roster() { return mock(ExternalBoardRosterService.class); }

        @Bean ExternalBoardAwardGroupService groupService(JdbcTemplate jdbc, ExternalBoardMapper boards, ExternalBoardRosterService roster) {
            return new ExternalBoardAwardGroupService(jdbc, boards, roster);
        }
    }
}
