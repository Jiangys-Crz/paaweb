package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import com.cwnupaa.backend.vo.RankItemVO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class ExternalBoardOrganizationTests {
    @Test
    void captureUsesConfiguredOrganizationModeAndKeepsImportedOrganization() {
        var service = new ExternalBoardService();
        var boards = mock(ExternalBoardMapper.class);
        var photos = mock(ResolverPhotoService.class);
        var imports = mock(ExternalBoardRosterService.class);
        var signups = mock(SignupPersonalMapper.class);
        var users = mock(UserMapper.class);
        var majors = mock(MajorMapper.class);
        var schools = mock(SchoolMapper.class);
        var universities = mock(UniversityMapper.class);
        ReflectionTestUtils.setField(service, "externalBoardMapper", boards);
        ReflectionTestUtils.setField(service, "resolverPhotoService", photos);
        ReflectionTestUtils.setField(service, "externalBoardRosterService", imports);
        ReflectionTestUtils.setField(service, "signupPersonalMapper", signups);
        ReflectionTestUtils.setField(service, "userMapper", users);
        ReflectionTestUtils.setField(service, "majorMapper", majors);
        ReflectionTestUtils.setField(service, "schoolMapper", schools);
        ReflectionTestUtils.setField(service, "universityMapper", universities);

        var event = new Event(); event.setEventId(1L); event.setName("比赛"); event.setIsTeam(0);
        var board = new ExternalBoard(); board.setBoardId(2L); board.setEventId(1L); board.setName("正式赛");
        var signup = new SignupPersonal(); signup.setUserId(3L); signup.setSeatNumber("A01");
        var user = new Users(); user.setUserId(3L); user.setRealName("系统选手"); user.setMajorId(5L);
        var major = new Major(); major.setMajorId(5L); major.setSchoolId(6L);
        var school = new School(); school.setSchoolId(6L); school.setSchoolName("系统学院"); school.setUniversityId(7L);
        var university = new University(); university.setUniversityId(7L); university.setUniversityName("系统大学");
        var imported = new RankItemVO(); imported.setItemId(-4L); imported.setName("外部选手");
        imported.setOrganization("外部学院"); imported.setMemberIds(List.of(-8L));
        when(boards.selectById(2L)).thenReturn(board);
        when(photos.photoEvent(2L)).thenReturn(event);
        when(photos.captureThumbnails(2L)).thenReturn(Map.of(-4L, "/capture/imported-thumbnail"));
        when(imports.rankRows(2L, false, false, false)).thenReturn(Map.of(-4L, imported));
        when(signups.selectList(any())).thenReturn(List.of(signup));
        when(users.selectBatchIds(anyCollection())).thenReturn(List.of(user));
        when(majors.selectBatchIds(anyCollection())).thenReturn(List.of(major));
        when(schools.selectBatchIds(anyCollection())).thenReturn(List.of(school));
        when(universities.selectBatchIds(anyCollection())).thenReturn(List.of(university));

        var defaultMode = service.captureRoster(2L);
        assertThat(defaultMode.organizationDisplay()).isEqualTo("school");
        assertThat(defaultMode.participants()).extracting(ExternalBoardService.CaptureParticipant::organization)
                .containsExactly("系统学院", "外部学院");

        board.setOrganizationDisplay("university");
        var universityMode = service.captureRoster(2L);
        assertThat(universityMode.organizationDisplay()).isEqualTo("university");
        assertThat(universityMode.participants()).containsExactly(
                new ExternalBoardService.CaptureParticipant("3", "系统选手", null, "系统大学", "A01", List.of("A01"), null),
                new ExternalBoardService.CaptureParticipant("-4", "外部选手", null, "外部学院", null, List.of(), "/capture/imported-thumbnail"));
    }

    @Test
    void displayModeChoosesCorrectNameAndFallsBackToUniversityLogo() {
        ExternalBoardService service = new ExternalBoardService();
        UserMapper users = mock(UserMapper.class);
        MajorMapper majors = mock(MajorMapper.class);
        SchoolMapper schools = mock(SchoolMapper.class);
        UniversityMapper universities = mock(UniversityMapper.class);
        ReflectionTestUtils.setField(service, "userMapper", users);
        ReflectionTestUtils.setField(service, "majorMapper", majors);
        ReflectionTestUtils.setField(service, "schoolMapper", schools);
        ReflectionTestUtils.setField(service, "universityMapper", universities);
        Users user = new Users(); user.setUserId(1L); user.setMajorId(2L);
        Major major = new Major(); major.setMajorId(2L); major.setSchoolId(3L);
        School school = new School(); school.setSchoolId(3L); school.setUniversityId(4L); school.setSchoolName("学院");
        University university = new University(); university.setUniversityId(4L); university.setUniversityName("大学"); university.setLogoFileId(5L);
        when(users.selectBatchIds(anyCollection())).thenReturn(List.of(user));
        when(majors.selectBatchIds(anyCollection())).thenReturn(List.of(major));
        when(schools.selectBatchIds(anyCollection())).thenReturn(List.of(school));
        when(universities.selectBatchIds(anyCollection())).thenReturn(List.of(university));
        RankItemVO row = new RankItemVO(); row.setMemberIds(List.of(1L));
        ReflectionTestUtils.invokeMethod(service, "enrichOrganizations", List.of(row), "school");
        assertThat(row.getOrganization()).isEqualTo("学院");
        assertThat(row.getOrganizationLogo()).isEqualTo("/api/file/image/5");
        school.setLogoFileId(6L);
        ReflectionTestUtils.invokeMethod(service, "enrichOrganizations", List.of(row), "school");
        assertThat(row.getOrganizationLogo()).isEqualTo("/api/file/image/6");
        ReflectionTestUtils.invokeMethod(service, "enrichOrganizations", List.of(row), "university");
        assertThat(row.getOrganization()).isEqualTo("大学");
        assertThat(row.getOrganizationLogo()).isEqualTo("/api/file/image/5");
    }
}
