package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.Event;
import com.cwnupaa.backend.entity.ExternalBoard;
import com.cwnupaa.backend.entity.SignupPersonal;
import com.cwnupaa.backend.entity.SignupTeam;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.EventMapper;
import com.cwnupaa.backend.mapper.SignupPersonalMapper;
import com.cwnupaa.backend.mapper.SignupTeamDetailMapper;
import com.cwnupaa.backend.mapper.SignupTeamMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.AdmissionTicketPdfService;
import com.cwnupaa.backend.service.BoardAdmissionTicketService;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Credential;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Owner;
import com.cwnupaa.backend.service.BoardAdmissionTicketService.Session;
import com.cwnupaa.backend.service.SchoolAdminScope;
import com.cwnupaa.backend.service.SchoolAdmissionTicketExportService;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SchoolAdmissionTicketExportTests {
    private static final long SCHOOL = 10L;
    private static final String PREFIX = "/admin/school-signup/admission-tickets";
    private final SchoolAdminScope scope = mock(SchoolAdminScope.class);
    private final EventMapper events = mock(EventMapper.class);
    private final BoardAdmissionTicketService boardTickets = mock(BoardAdmissionTicketService.class);
    private final AdmissionTicketPdfService pdf = spy(new AdmissionTicketPdfService());
    private SqlSession sqlSession;
    private JdbcTemplate db;
    private SchoolAdmissionTicketExportService service;
    private MockMvc mvc;

    @BeforeEach
    void setup() throws Exception {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:school_proof_export;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(dataSource);
        db.execute("DROP ALL OBJECTS");
        db.execute("CREATE TABLE school(school_id BIGINT PRIMARY KEY, university_id BIGINT)");
        db.execute("CREATE TABLE major(major_id BIGINT PRIMARY KEY, school_id BIGINT)");
        db.execute("CREATE TABLE users(user_id BIGINT PRIMARY KEY, major_id BIGINT, real_name TEXT, number_id TEXT, gender INTEGER, grade_year TEXT, edu_bg TEXT, id_photo_file_id BIGINT)");
        db.execute("""
                CREATE TABLE signup_personal(signup_id BIGINT PRIMARY KEY, event_id BIGINT, user_id BIGINT,
                    status TEXT, signup_time TIMESTAMP, is_ranking INTEGER, advisor TEXT, contest_account TEXT,
                    contest_password TEXT, seat_number TEXT, type TEXT, created_by_user_id BIGINT, signup_source TEXT)
                """);
        db.execute("""
                CREATE TABLE signup_team(signup_id BIGINT PRIMARY KEY, event_id BIGINT, source_team_id BIGINT,
                    team_name TEXT, status TEXT, signup_time TIMESTAMP, is_ranking INTEGER, advisor TEXT, type TEXT,
                    contest_account TEXT, contest_password TEXT, seat_number TEXT, created_by_user_id BIGINT, signup_source TEXT)
                """);
        db.execute("""
                CREATE TABLE signup_team_detail(detail_id BIGINT PRIMARY KEY, signup_team_id BIGINT, user_id BIGINT,
                    member_order INTEGER, contest_account TEXT, contest_password TEXT, seat_number TEXT)
                """);
        db.update("INSERT INTO school VALUES (11, 10), (21, 20)");
        db.update("INSERT INTO major VALUES (11, 11), (21, 21)");
        db.update("INSERT INTO users(user_id, major_id, real_name) VALUES (1, 11, '本校甲'), (2, 21, '外校乙'), (3, 11, '本校丙/组'), (4, NULL, '未知学校')");
        when(scope.containsUser(any(Users.class), eq(SCHOOL))).thenAnswer(call -> Long.valueOf(11L).equals(call.<Users>getArgument(0).getMajorId()));
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        var sessions = factory.getObject();
        List.of(SignupPersonalMapper.class, SignupTeamMapper.class, SignupTeamDetailMapper.class, UserMapper.class)
                .forEach(sessions.getConfiguration()::addMapper);
        sqlSession = sessions.openSession();
        service = new SchoolAdmissionTicketExportService(scope, events, sqlSession.getMapper(SignupPersonalMapper.class),
                sqlSession.getMapper(SignupTeamMapper.class), sqlSession.getMapper(SignupTeamDetailMapper.class),
                sqlSession.getMapper(UserMapper.class), boardTickets, pdf);
        mvc = MockMvcBuilders.standaloneSetup(new SchoolAdmissionTicketController(scope, service)).build();
    }

    @AfterEach
    void closeSession() { if (sqlSession != null) sqlSession.close(); }

    @Test
    void requiresSchoolScopeAndOnlyStreamsApprovedInSchoolParticipantsWithCompleteCredentials() throws Exception {
        db.update("""
                INSERT INTO signup_personal(signup_id, event_id, user_id, status, contest_account, contest_password, seat_number)
                VALUES (101, 5, 1, 'approved', 'here', 'pass', '1'), (102, 5, 2, 'approved', 'elsewhere', 'other', '2'),
                       (103, 5, 3, 'pending', 'pending', 'pass', '3'), (104, 5, 3, 'approved', 'incomplete', '', '4'),
                       (105, 6, 3, 'approved', 'other-event', 'pass', '5')
                """);
        var event = event(0, true);
        when(events.selectById(5L)).thenReturn(event);
        doAnswer(call -> call.<SignupPersonal>getArgument(1).getContestAccount().getBytes(StandardCharsets.UTF_8))
                .when(pdf).renderPersonal(eq(event), any(), any());

        when(scope.requireUniversityId(any())).thenReturn(null);
        when(scope.requireUniversityId(any())).thenReturn(null);
        mvc.perform(get(PREFIX + "/export").param("eventId", "5")).andExpect(status().isForbidden());
        verifyNoInteractions(events);
        when(scope.requireUniversityId(any())).thenReturn(SCHOOL);
        var pending = mvc.perform(get(PREFIX + "/export").param("eventId", "5"))
                .andExpect(request().asyncStarted()).andReturn();
        byte[] output = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(content().contentType("application/zip"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().exists("Content-Disposition")).andReturn().getResponse().getContentAsByteArray();
        assertThat(entries(output)).containsExactly(new Entry("1_本校甲_参赛证明.pdf", "here"));
        verify(pdf).renderPersonal(eq(event), any(), argThat(user -> user.getUserId().equals(1L)));
    }

    @Test
    void validatesSessionAndDoesNotFetchMixedTeamCredentialsOrFallBackToEventCredentials() throws Exception {
        var event = event(1, false);
        when(events.selectById(5L)).thenReturn(event);
        var board = new ExternalBoard();
        board.setName("正赛");
        when(boardTickets.board(5L, 7L, false)).thenReturn(board);
        when(boardTickets.isOpen(7L)).thenReturn(true);
        when(boardTickets.rules(7L)).thenReturn("场次规则");
        when(boardTickets.sessions(5L)).thenReturn(List.of(new Session(7L, "正赛", true, null), new Session(8L, "内部", false, null)));
        assertThat(service.sessions(5L)).extracting(Session::boardId).containsExactly(7L);
        assertThatThrownBy(() -> service.prepare(5L, null, SCHOOL)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("停止下载");
        assertThatThrownBy(() -> service.prepare(5L, 99L, SCHOOL)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("不存在该场次");

        db.update("""
                INSERT INTO signup_team(signup_id, event_id, team_name, status, contest_account, contest_password, seat_number)
                VALUES (201, 5, '本校队', 'approved', 'main-account', 'main-password', 'main-seat'),
                       (202, 5, '混校队', 'approved', 'mixed', 'secret', '2'),
                       (203, 5, '未审核', 'pending', 'pending', 'secret', '3'),
                       (204, 5, '成员待确认', 'approved', 'unknown', 'secret', '4'),
                       (205, 5, '未导入场次信息', 'approved', 'main-account', 'main-password', 'main-seat')
                """);
        db.update("""
                INSERT INTO signup_team_detail(detail_id, signup_team_id, user_id, member_order)
                VALUES (1, 201, 1, 1), (2, 201, 3, 2), (3, 202, 1, 1), (4, 202, 2, 2),
                       (5, 203, 1, 1), (6, 204, 1, 1), (7, 204, 4, 2), (8, 205, 3, 1)
                """);
        when(boardTickets.credential(7L, new Owner(null, 201L, 1L))).thenReturn(new Credential("board-1", "board-password", "one"));
        when(boardTickets.credential(7L, new Owner(null, 201L, 2L))).thenReturn(new Credential("board-2", "board-password", "two"));
        doAnswer(call -> {
            assertThat(call.<Event>getArgument(0).getAdmissionTicketRules()).isEqualTo("场次规则");
            assertThat(call.<SignupTeam>getArgument(1).getContestAccount()).isNull();
            List<Users> names = call.getArgument(4);
            return String.join(",", names.stream().map(Users::getRealName).toList()).getBytes(StandardCharsets.UTF_8);
        }).when(pdf).renderTeam(any(), any(), any(), any(), any());
        var output = new ByteArrayOutputStream();
        service.prepare(5L, 7L, SCHOOL).writeTo(output);
        assertThat(entries(output.toByteArray())).containsExactly(
                new Entry("1_本校甲_参赛证明.pdf", "本校甲,本校丙/组"),
                new Entry("2_本校丙_组_参赛证明.pdf", "本校丙/组"));
        verify(boardTickets, never()).credential(eq(7L), argThat(owner -> owner.teamSignupId() >= 202 && owner.teamSignupId() <= 204));
    }

    private Event event(int isTeam, boolean open) {
        Event event = new Event();
        event.setEventId(5L);
        event.setName("样例赛事");
        event.setIsTeam(isTeam);
        event.setAdmissionTicketOpen(open);
        event.setEventEnd(LocalDateTime.now().plusDays(1));
        return event;
    }

    private static List<Entry> entries(byte[] output) throws Exception {
        List<Entry> entries = new ArrayList<>();
        try (var archive = new ZipInputStream(new ByteArrayInputStream(output))) {
            for (var item = archive.getNextEntry(); item != null; item = archive.getNextEntry()) {
                entries.add(new Entry(item.getName(), new String(archive.readAllBytes(), StandardCharsets.UTF_8)));
            }
        }
        return entries;
    }

    private record Entry(String fileName, String content) { }
}
