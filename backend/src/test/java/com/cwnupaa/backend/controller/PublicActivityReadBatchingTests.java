package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.service.ExternalBoardService;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.vo.EventSignupVO;
import com.cwnupaa.backend.vo.EventVO;
import com.cwnupaa.backend.vo.TrainingTeacherVO;
import com.cwnupaa.backend.vo.TrainingVO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicActivityReadBatchingTests {
    @Test
    void eventListBatchesMetadataCountsAndAttachmentsWithoutChangingVisibilityOrOrder() {
        EventController controller = new EventController();
        EventMapper events = dependency(controller, "eventMapper", EventMapper.class);
        SignupPersonalMapper personal = dependency(controller, "signupPersonalMapper", SignupPersonalMapper.class);
        SignupTeamMapper teams = dependency(controller, "signupTeamMapper", SignupTeamMapper.class);
        ContestCategoryMapper categories = dependency(controller, "categoryMapper", ContestCategoryMapper.class);
        TermMapper terms = dependency(controller, "termMapper", TermMapper.class);
        FileRelationMapper relations = dependency(controller, "fileRelationMapper", FileRelationMapper.class);
        FileSystemMapper files = dependency(controller, "fileMapper", FileSystemMapper.class);
        FileAccessPolicy policy = dependency(controller, "fileAccessPolicy", FileAccessPolicy.class);

        Event upcoming = event(3L, 1, 2);
        Event registering = event(2L, 0, -1);
        Event ongoing = event(1L, 0, -3);
        registering.setCategoryId(5L);
        upcoming.setCategoryId(5L);
        registering.setTermId(6L);
        upcoming.setTermId(6L);
        when(events.selectList(any())).thenReturn(List.of(upcoming, registering, ongoing));
        ContestCategory category = new ContestCategory(); category.setCategoryId(5L); category.setName("团队赛类目");
        Term term = new Term(); term.setTermId(6L); term.setTermName("秋季");
        when(categories.selectBatchIds(List.of(5L))).thenReturn(List.of(category));
        when(terms.selectBatchIds(List.of(6L))).thenReturn(List.of(term));
        when(teams.selectMaps(any())).thenReturn(List.of(Map.of("event_id", 3L, "signup_count", 5L)));
        when(personal.selectMaps(any())).thenReturn(List.of(Map.of("event_id", 1L, "signup_count", 2L)));
        when(relations.selectList(any())).thenReturn(List.of(relation(3L, 10L), relation(3L, 10L), relation(2L, 10L), relation(2L, 11L)));
        FileSystem shared = file(10L), hidden = file(11L);
        when(files.selectBatchIds(Set.of(10L, 11L))).thenReturn(List.of(hidden, shared));
        when(policy.canAccess(shared, null)).thenReturn(true);

        List<EventVO> result = controller.list().getData();
        assertThat(result).extracting(EventVO::getEventId).containsExactly(3L, 2L, 1L);
        assertThat(result).extracting(EventVO::getSignupCount).containsExactly(5L, 0L, 2L);
        assertThat(result).extracting(EventVO::getState).containsExactly("pending", "registering", "ongoing");
        assertThat(result).extracting(EventVO::getCategoryName).containsExactly("团队赛类目", "团队赛类目", null);
        assertThat(result).extracting(EventVO::getTermName).containsExactly("秋季", "秋季", null);
        assertThat(result).extracting(EventVO::getAttachments).containsExactly(List.of(shared), List.of(shared), null);
        verify(categories).selectBatchIds(List.of(5L));
        verify(terms).selectBatchIds(List.of(6L));
        verify(relations).selectList(any());
        verify(files).selectBatchIds(Set.of(10L, 11L));
        verify(policy).canAccess(shared, null);
        verify(policy).canAccess(hidden, null);
        verify(categories, never()).selectById(any());
        verify(terms, never()).selectById(any());
        verify(teams, never()).countApproved(any());
        verify(personal, never()).countApproved(any());
        ArgumentCaptor<QueryWrapper<SignupTeam>> groupCount = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(teams).selectMaps(groupCount.capture());
        assertCountQuery(groupCount.getValue(), "event_id", 3L);
        ArgumentCaptor<QueryWrapper<SignupPersonal>> personalCount = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(personal).selectMaps(personalCount.capture());
        assertCountQuery(personalCount.getValue(), "event_id", 2L, 1L);
    }

    @Test
    void trainingListBatchesOrderedTeachersLegacyFallbackPublishersTermsAndCounts() {
        TrainingController controller = new TrainingController();
        TrainingMapper trainings = dependency(controller, "trainingMapper", TrainingMapper.class);
        TrainingTeacherMapper teachers = dependency(controller, "trainingTeacherMapper", TrainingTeacherMapper.class);
        UserMapper users = dependency(controller, "userMapper", UserMapper.class);
        TermMapper terms = dependency(controller, "termMapper", TermMapper.class);
        TrainingSignupMapper signups = dependency(controller, "trainingSignupMapper", TrainingSignupMapper.class);
        Training current = training(3L, 2);
        current.setPublisherName("已设置的发布者");
        current.setPublisherId(99L);
        current.setTeacherId(99L);
        current.setTermId(1L);
        Training legacy = training(2L, -1);
        legacy.setTeacherId(11L);
        legacy.setPublisherId(13L);
        legacy.setTermId(1L);
        Training ended = training(1L, -4);
        when(trainings.selectList(any())).thenReturn(List.of(current, legacy, ended));
        when(teachers.selectList(any())).thenReturn(List.of(trainingTeacher(3L, 12L), trainingTeacher(3L, 11L)));
        when(users.selectBatchIds(Set.of(11L, 12L, 13L))).thenReturn(List.of(user(11L, "第二讲师"), user(13L, "发布老师"), user(12L, "主讲教师")));
        Term term = new Term(); term.setTermId(1L); term.setTermName("秋季");
        when(terms.selectBatchIds(List.of(1L))).thenReturn(List.of(term));
        when(signups.selectMaps(any())).thenReturn(List.of(Map.of("train_id", 2L, "signup_count", 7L)));

        List<TrainingVO> result = controller.list().getData();
        assertThat(result).extracting(TrainingVO::getTrainId).containsExactly(3L, 2L, 1L);
        assertThat(result).extracting(TrainingVO::getState).containsExactly("pending", "registering", "ended");
        assertThat(result).extracting(TrainingVO::getSignupCount).containsExactly(0L, 7L, 0L);
        assertThat(result).extracting(TrainingVO::getPublisherName).containsExactly("已设置的发布者", "发布老师", "PAAWeb");
        assertThat(result).extracting(TrainingVO::getTermName).containsExactly("秋季", "秋季", null);
        assertThat(result).extracting(TrainingVO::getTeacherName).containsExactly("主讲教师、第二讲师", "第二讲师", "");
        assertThat(result.getFirst().getTeachers()).extracting(TrainingTeacherVO::getTeacherId).containsExactly(12L, 11L);
        assertThat(result.getFirst().getTeacherAccount()).isEqualTo("account12");
        verify(users).selectBatchIds(Set.of(11L, 12L, 13L));
        verify(terms).selectBatchIds(List.of(1L));
        verify(users, never()).selectById(any());
        verify(terms, never()).selectById(any());
        verify(signups, never()).countApproved(any());
        ArgumentCaptor<QueryWrapper<TrainingTeacher>> teacherQuery = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(teachers).selectList(teacherQuery.capture());
        assertThat(teacherQuery.getValue().getSqlSegment()).contains("ORDER BY sort_order ASC,training_teacher_id ASC");
        ArgumentCaptor<QueryWrapper<TrainingSignup>> groupCount = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(signups).selectMaps(groupCount.capture());
        assertCountQuery(groupCount.getValue(), "train_id", 3L, 2L, 1L);
    }

    @Test
    void publicTeamSignupsBatchMembersAndSchoolsAndKeepPublicFieldsAndPagination() {
        EventController controller = new EventController();
        EventMapper events = dependency(controller, "eventMapper", EventMapper.class);
        SignupTeamMapper teams = dependency(controller, "signupTeamMapper", SignupTeamMapper.class);
        SignupTeamDetailMapper members = dependency(controller, "signupTeamDetailMapper", SignupTeamDetailMapper.class);
        UserMapper users = dependency(controller, "userMapper", UserMapper.class);
        MajorMapper majors = dependency(controller, "majorMapper", MajorMapper.class);
        SchoolMapper schools = dependency(controller, "schoolMapper", SchoolMapper.class);
        UniversityMapper universities = dependency(controller, "universityMapper", UniversityMapper.class);
        ExternalBoardService boards = dependency(controller, "externalBoards", ExternalBoardService.class);
        when(events.selectById(9L)).thenReturn(event(9L, 1, 0));
        SignupTeam first = signupTeam(20L, "先显示队伍");
        SignupTeam second = signupTeam(10L, "后显示队伍");
        Page<SignupTeam> teamPage = new Page<>(2, 2, 5); teamPage.setRecords(List.of(first, second));
        when(teams.selectPublicSignupPage(any(), eq(9L), eq("approved"), eq("official"), eq("队伍"))).thenReturn(teamPage);
        when(members.selectList(any())).thenReturn(List.of(member(10L, 3L), member(20L, 1L), member(20L, 2L), member(10L, 4L)));
        var leader1 = user(1L, "甲队长"); leader1.setMajorId(50L);
        var leader2 = user(3L, "乙队长"); leader2.setMajorId(50L);
        when(users.selectBatchIds(any())).thenReturn(List.of(user(4L, "乙队员"), user(2L, "甲队员"), leader2, leader1));
        Major major = new Major(); major.setMajorId(50L); major.setSchoolId(60L); major.setMajorName("计算机");
        School school = new School(); school.setSchoolId(60L); school.setUniversityId(70L); school.setSchoolName("计算机学院");
        University university = new University(); university.setUniversityId(70L); university.setUniversityName("大学");
        when(majors.selectBatchIds(List.of(50L))).thenReturn(List.of(major));
        when(schools.selectBatchIds(List.of(60L))).thenReturn(List.of(school));
        when(universities.selectBatchIds(List.of(70L))).thenReturn(List.of(university));

        Page<EventSignupVO> result = controller.publicSignups(9L, 2, 2, "队伍", "official").getData();
        assertThat(result.getCurrent()).isEqualTo(2L);
        assertThat(result.getSize()).isEqualTo(2L);
        assertThat(result.getTotal()).isEqualTo(5L);
        assertThat(result.getRecords()).extracting(EventSignupVO::getTeamName).containsExactly("先显示队伍", "后显示队伍");
        assertThat(result.getRecords()).extracting(EventSignupVO::getMembersContent).containsExactly("甲队长, 甲队员", "乙队长, 乙队员");
        assertThat(result.getRecords()).allSatisfy(record -> {
            assertThat(record.getSchoolName()).isEqualTo("计算机学院");
            assertThat(record.getMajorName()).isEqualTo("计算机");
            assertThat(record.getUniversityName()).isEqualTo("大学");
            assertThat(record.getNumberId()).isNull();
            assertThat(record.getContestAccount()).isNull();
        });
        verify(boards).enrichSignupOrganizations(9L, Map.of(result.getRecords().getFirst(), 1L, result.getRecords().getLast(), 3L));
        verify(users).selectBatchIds(argThat(ids -> ids.size() == 4 && ids.containsAll(Set.of(1L, 2L, 3L, 4L))));
        verify(majors).selectBatchIds(List.of(50L));
        verify(schools).selectBatchIds(List.of(60L));
        verify(universities).selectBatchIds(List.of(70L));
        verify(users, never()).selectById(any());
        verify(majors, never()).selectById(any());
        verify(schools, never()).selectById(any());
        verify(universities, never()).selectById(any());
        ArgumentCaptor<QueryWrapper<SignupTeamDetail>> detailQuery = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(members).selectList(detailQuery.capture());
        assertThat(detailQuery.getValue().getSqlSegment()).contains("signup_team_id IN", "ORDER BY member_order ASC,detail_id ASC");
    }

    @Test
    void publicPersonalSignupsKeepOnlyPublicFieldsAndDoNotReadEmptyOrganizationIds() {
        EventController controller = new EventController();
        EventMapper events = dependency(controller, "eventMapper", EventMapper.class);
        SignupPersonalMapper signups = dependency(controller, "signupPersonalMapper", SignupPersonalMapper.class);
        UserMapper users = dependency(controller, "userMapper", UserMapper.class);
        MajorMapper majors = dependency(controller, "majorMapper", MajorMapper.class);
        SchoolMapper schools = dependency(controller, "schoolMapper", SchoolMapper.class);
        UniversityMapper universities = dependency(controller, "universityMapper", UniversityMapper.class);
        ExternalBoardService boards = dependency(controller, "externalBoards", ExternalBoardService.class);
        when(events.selectById(9L)).thenReturn(event(9L, 0, 0));
        SignupPersonal signup = new SignupPersonal(); signup.setUserId(1L); signup.setAdvisor("导师"); signup.setType("girl");
        signup.setContestAccount("private-account");
        Page<SignupPersonal> page = new Page<>(1, 10, 1); page.setRecords(List.of(signup));
        when(signups.selectPublicSignupPage(any(), eq(9L), eq("approved"), eq("girl"), isNull())).thenReturn(page);
        Users user = user(1L, "参赛人"); user.setGradeYear("2026"); user.setNumberId("private-student-number");
        when(users.selectBatchIds(List.of(1L))).thenReturn(List.of(user));

        EventSignupVO result = controller.publicSignups(9L, 1, 10, null, "girl").getData().getRecords().getFirst();
        assertThat(result.getRealName()).isEqualTo("参赛人");
        assertThat(result.getGradeYear()).isEqualTo("2026");
        assertThat(result.getTeamType()).isEqualTo("girl");
        assertThat(result.getAdvisor()).isEqualTo("导师");
        assertThat(result.getNumberId()).isNull();
        assertThat(result.getContestAccount()).isNull();
        verify(users).selectBatchIds(List.of(1L));
        verify(users, never()).selectById(any());
        verifyNoInteractions(majors, schools, universities);
        verify(boards).enrichSignupOrganizations(9L, Map.of(result, 1L));
    }

    @Test
    void groupedMapperQueriesReadOnlyApprovedRowsForTheMatchingActivityAndRegistrationType() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:public_activity_counts;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE signup_personal (event_id BIGINT, status VARCHAR)");
        jdbc.execute("CREATE TABLE signup_team (event_id BIGINT, status VARCHAR)");
        jdbc.execute("CREATE TABLE training_signup (train_id BIGINT, status VARCHAR)");
        jdbc.update("INSERT INTO signup_personal VALUES (1, 'approved'), (2, 'approved'), (2, 'approved'), (2, 'pending'), (3, 'cancelled')");
        jdbc.update("INSERT INTO signup_team VALUES (1, 'approved'), (1, 'rejected'), (2, 'approved')");
        jdbc.update("INSERT INTO training_signup VALUES (2, 'approved'), (2, 'approved'), (2, 'rejected'), (3, 'pending')");
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(SignupPersonalMapper.class);
        config.addMapper(SignupTeamMapper.class);
        config.addMapper(TrainingSignupMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(config);
        try (var session = factory.getObject().openSession()) {
            var eventController = new EventController();
            EventMapper events = dependency(eventController, "eventMapper", EventMapper.class);
            dependency(eventController, "categoryMapper", ContestCategoryMapper.class);
            dependency(eventController, "termMapper", TermMapper.class);
            dependency(eventController, "fileRelationMapper", FileRelationMapper.class);
            ReflectionTestUtils.setField(eventController, "signupPersonalMapper", session.getMapper(SignupPersonalMapper.class));
            ReflectionTestUtils.setField(eventController, "signupTeamMapper", session.getMapper(SignupTeamMapper.class));
            when(events.selectList(any())).thenReturn(List.of(event(1L, 1, 2), event(2L, 0, 1), event(3L, 0, 0)));
            assertThat(eventController.list().getData()).extracting(EventVO::getSignupCount).containsExactly(1L, 2L, 0L);

            var trainingController = new TrainingController();
            TrainingMapper trainings = dependency(trainingController, "trainingMapper", TrainingMapper.class);
            dependency(trainingController, "trainingTeacherMapper", TrainingTeacherMapper.class);
            ReflectionTestUtils.setField(trainingController, "trainingSignupMapper", session.getMapper(TrainingSignupMapper.class));
            when(trainings.selectList(any())).thenReturn(List.of(training(2L, 2), training(3L, 1)));
            assertThat(trainingController.list().getData()).extracting(TrainingVO::getSignupCount).containsExactly(2L, 0L);
        }
    }

    private static void assertCountQuery(QueryWrapper<?> query, String idColumn, Long... ids) {
        assertThat(query.getSqlSelect()).isEqualTo(idColumn + ",COUNT(*) AS signup_count");
        assertThat(query.getSqlSegment()).contains("status =", idColumn + " IN", "GROUP BY " + idColumn);
        assertThat(query.getParamNameValuePairs().values()).contains("approved").contains(ids);
    }

    private static <T> T dependency(Object controller, String field, Class<T> type) {
        T mock = mock(type);
        ReflectionTestUtils.setField(controller, field, mock);
        return mock;
    }

    private static Event event(long id, int team, int signupDays) {
        LocalDateTime starts = LocalDateTime.now().plusDays(signupDays);
        Event event = new Event();
        event.setEventId(id);
        event.setIsTeam(team);
        event.setSignupStart(starts);
        event.setSignupEnd(starts.plusDays(2));
        event.setEventStart(starts.plusDays(2).plusHours(1));
        event.setEventEnd(starts.plusDays(4));
        return event;
    }

    private static Training training(long id, int signupDays) {
        Training training = new Training();
        training.setTrainId(id);
        training.setSignupStart(LocalDateTime.now().plusDays(signupDays));
        training.setSignupEnd(training.getSignupStart().plusDays(2));
        return training;
    }

    private static TrainingTeacher trainingTeacher(long training, long user) {
        TrainingTeacher teacher = new TrainingTeacher(); teacher.setTrainId(training); teacher.setTeacherId(user); return teacher;
    }

    private static FileRelation relation(long event, long file) {
        FileRelation relation = new FileRelation(); relation.setBusinessId(event); relation.setFileId(file); return relation;
    }

    private static FileSystem file(long id) {
        FileSystem file = new FileSystem(); file.setFileId(id); return file;
    }

    private static Users user(long id, String name) {
        Users user = new Users(); user.setUserId(id); user.setRealName(name); user.setUserAccount("account" + id); return user;
    }

    private static SignupTeam signupTeam(long id, String name) {
        SignupTeam signup = new SignupTeam(); signup.setSignupId(id); signup.setTeamName(name); return signup;
    }

    private static SignupTeamDetail member(long signup, long user) {
        SignupTeamDetail detail = new SignupTeamDetail(); detail.setSignupTeamId(signup); detail.setUserId(user); return detail;
    }
}
