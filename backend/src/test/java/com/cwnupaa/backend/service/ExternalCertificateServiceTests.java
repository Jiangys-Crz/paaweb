package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.CertificateGrant;
import com.cwnupaa.backend.entity.CertificateIssue;
import com.cwnupaa.backend.entity.CertificateIssueMember;
import com.cwnupaa.backend.entity.CertificateLevel;
import com.cwnupaa.backend.entity.CertificateMember;
import com.cwnupaa.backend.entity.CertificateType;
import com.cwnupaa.backend.entity.CertificateVerify;
import com.cwnupaa.backend.entity.ContestCategory;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Major;
import com.cwnupaa.backend.entity.School;
import com.cwnupaa.backend.entity.University;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.CertificateGrantMapper;
import com.cwnupaa.backend.mapper.CertificateIssueMapper;
import com.cwnupaa.backend.mapper.CertificateIssueMemberMapper;
import com.cwnupaa.backend.mapper.CertificateLevelMapper;
import com.cwnupaa.backend.mapper.CertificateMemberMapper;
import com.cwnupaa.backend.mapper.CertificateTypeMapper;
import com.cwnupaa.backend.mapper.CertificateVerifyMapper;
import com.cwnupaa.backend.mapper.ContestCategoryMapper;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.MajorMapper;
import com.cwnupaa.backend.mapper.SchoolMapper;
import com.cwnupaa.backend.mapper.UniversityMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.vo.ExternalCertificateListVO;
import com.cwnupaa.backend.vo.ExternalCertificateVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExternalCertificateServiceTests {
    @Mock private UserMapper userMapper;
    @Mock private MajorMapper majorMapper;
    @Mock private SchoolMapper schoolMapper;
    @Mock private UniversityMapper universityMapper;
    @Mock private CertificateGrantMapper grantMapper;
    @Mock private CertificateIssueMapper issueMapper;
    @Mock private CertificateIssueMemberMapper issueMemberMapper;
    @Mock private CertificateTypeMapper typeMapper;
    @Mock private CertificateLevelMapper levelMapper;
    @Mock private CertificateVerifyMapper verifyMapper;
    @Mock private CertificateMemberMapper memberMapper;
    @Mock private ContestCategoryMapper categoryMapper;
    @Mock private FileSystemMapper fileMapper;
    @Mock private CertificateIdentityService certificateIdentityService;
    @Mock private CertificateExternalTokenService tokenService;

    @InjectMocks private ExternalCertificateService service;

    private Users user;
    private CertificateLevel level;

    @BeforeEach
    void setUp() {
        user = new Users();
        user.setUserId(10L);
        user.setNumberId("20220001");
        user.setRealName("张三");
        user.setMajorId(100L);
        user.setClassName("2022级1班");
        user.setAccountStatus("normal");

        Major major = new Major();
        major.setMajorId(100L);
        major.setSchoolId(200L);
        major.setMajorName("计算机科学与技术");
        School school = new School();
        school.setSchoolId(200L);
        school.setUniversityId(300L);
        school.setSchoolName("计算机学院");
        University university = new University();
        university.setUniversityId(300L);
        university.setUniversityName("示例大学");

        when(userMapper.selectList(any())).thenReturn(List.of(user));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user));
        when(majorMapper.selectBatchIds(any())).thenReturn(List.of(major));
        when(schoolMapper.selectBatchIds(any())).thenReturn(List.of(school));
        when(universityMapper.selectBatchIds(any())).thenReturn(List.of(university));

        level = new CertificateLevel();
        level.setLevelId(11L);
        level.setName("蓝桥杯");
        level.setLevelType("国家级");
        level.setRankType("一等奖");
        when(levelMapper.selectList(any())).thenReturn(List.of(level));

        when(tokenService.issueGrant(anyLong())).thenReturn("grant-token");
        when(tokenService.issueVerify(anyLong(), anyLong())).thenReturn("verify-token");
        when(certificateIdentityService.owns(any(), any())).thenReturn(true);
    }

    @Test
    void returnsOfficialIssuedCertificateWithAcademicInfoAndDownloadLinks() {
        CertificateGrant grant = grant(501L, 900L, null);
        CertificateIssue issue = issue(900L, "active");
        CertificateType type = type(1L, 11L, "蓝桥杯", "国家级", 0);
        CertificateIssueMember member = issueMember(900L, "张三", "20220001");

        when(grantMapper.selectList(any())).thenReturn(List.of(grant), List.of());
        when(issueMapper.selectBatchIds(any())).thenReturn(List.of(issue));
        when(typeMapper.selectBatchIds(any())).thenReturn(List.of(type));
        when(issueMemberMapper.selectList(any())).thenReturn(List.of(member));

        ExternalCertificateListVO result = service.list("示例大学", "20220001",
                ExternalCertificateService.CertificateSource.ISSUED, "https://example.com/api");

        assertThat(result.isRegistered()).isTrue();
        assertThat(result.getStudent().getRealName()).isEqualTo("张三");
        assertThat(result.getStudent().getCollegeName()).isEqualTo("计算机学院");
        assertThat(result.getStudent().getMajorName()).isEqualTo("计算机科学与技术");
        assertThat(result.getStudent().getClassName()).isEqualTo("2022级1班");
        assertThat(result.getTotal()).isEqualTo(1);

        ExternalCertificateVO certificate = result.getCertificates().get(0);
        assertThat(certificate.getCertificateId()).isEqualTo("issued:900");
        assertThat(certificate.getSource()).isEqualTo("issued");
        assertThat(certificate.getCertificateNo()).isEqualTo("CERT-001");
        assertThat(certificate.getUniversityName()).isEqualTo("示例大学");
        assertThat(certificate.getCollegeName()).isEqualTo("计算机学院");
        assertThat(certificate.getMajorName()).isEqualTo("计算机科学与技术");
        assertThat(certificate.getClassName()).isEqualTo("2022级1班");
        assertThat(certificate.getContestLevel()).isEqualTo("国家级");
        assertThat(certificate.getContestName()).isEqualTo("蓝桥杯");
        assertThat(certificate.getAwardLevel()).isEqualTo("一等奖");
        assertThat(certificate.getAwardDate()).isEqualTo("2026-05-20");
        assertThat(certificate.getTeamType()).isEqualTo("个人");
        assertThat(certificate.getStudentNames()).isEqualTo("张三");
        assertThat(certificate.getStudentIds()).isEqualTo("20220001");
        assertThat(certificate.getRecipients()).hasSize(1);
        assertThat(certificate.getRecipients().get(0).getCollegeName()).isEqualTo("计算机学院");
        assertThat(certificate.getFileType()).isEqualTo("PDF");
        assertThat(certificate.getPreviewUrl()).isEqualTo("https://example.com/api/external/certificate/file/grant-token/preview");
        assertThat(certificate.getDownloadUrl()).isEqualTo("https://example.com/api/external/certificate/file/grant-token/download");
    }

    @Test
    void returnsApprovedVerifiedAwardWithAdvisorCategoryAndRemark() {
        CertificateVerify verify = verify(700L);
        CertificateMember member = verifiedMember(700L);
        ContestCategory category = new ContestCategory();
        category.setCategoryId(20L);
        category.setName("程序设计类");
        FileSystem file = new FileSystem();
        file.setFileId(88L);
        file.setName("award.png");
        file.setType("png");

        when(verifyMapper.selectMyHonorWall(10L)).thenReturn(List.of(verify));
        when(memberMapper.selectList(any())).thenReturn(List.of(member), List.of(member));
        when(verifyMapper.selectBatchIds(any())).thenReturn(List.of(verify));
        when(categoryMapper.selectBatchIds(any())).thenReturn(List.of(category));
        when(fileMapper.selectBatchIds(any())).thenReturn(List.of(file));

        ExternalCertificateListVO result = service.list("示例大学", "20220001",
                ExternalCertificateService.CertificateSource.VERIFIED, "https://example.com/api");

        assertThat(result.getTotal()).isEqualTo(1);
        ExternalCertificateVO certificate = result.getCertificates().get(0);
        assertThat(certificate.getSource()).isEqualTo("verified");
        assertThat(certificate.getContestLevel()).isEqualTo("国家级");
        assertThat(certificate.getContestCategory()).isEqualTo("程序设计类");
        assertThat(certificate.getContestName()).isEqualTo("ACM-ICPC 校赛");
        assertThat(certificate.getAwardLevel()).isEqualTo("一等奖");
        assertThat(certificate.getFirstAdvisor()).isEqualTo("王老师");
        assertThat(certificate.getRemark()).isEqualTo("校赛");
        assertThat(certificate.getAwardDate()).isEqualTo("2026-04-01");
        assertThat(certificate.getFileType()).isEqualTo("PNG");
        assertThat(certificate.getFileName()).isEqualTo("award.png");
        assertThat(certificate.getPreviewUrl()).contains("/external/certificate/file/verify-token/preview");
    }

    @Test
    void groupsLegacyTeamGrantsAndReturnsAllRecipients() {
        when(userMapper.selectList(any())).thenReturn(List.of());
        CertificateGrant first = grant(601L, null, "group-1");
        CertificateGrant second = grant(602L, null, "group-1");
        second.setUserAccount("20220002");
        second.setRealName("李四");
        CertificateType type = type(1L, 11L, "数学建模", "省级", 1);
        CertificateLevel provincial = new CertificateLevel();
        provincial.setLevelId(11L);
        provincial.setLevelType("省级");
        provincial.setRankType("二等奖");

        when(grantMapper.selectList(any())).thenReturn(List.of(first), List.of(first, second));
        when(typeMapper.selectBatchIds(any())).thenReturn(List.of(type));
        when(levelMapper.selectList(any())).thenReturn(List.of(provincial));

        ExternalCertificateListVO result = service.list("示例大学", "20220001",
                ExternalCertificateService.CertificateSource.ISSUED, "https://example.com/api");

        assertThat(result.isRegistered()).isFalse();
        assertThat(result.getStudent()).isNull();
        assertThat(result.getTotal()).isEqualTo(1);
        ExternalCertificateVO certificate = result.getCertificates().get(0);
        assertThat(certificate.getCertificateId()).isEqualTo("grant:601");
        assertThat(certificate.getTeamType()).isEqualTo("团队");
        assertThat(certificate.getContestLevel()).isEqualTo("省级");
        assertThat(certificate.getAwardLevel()).isEqualTo("二等奖");
        assertThat(certificate.getStudentNames()).isEqualTo("张三、李四");
        assertThat(certificate.getStudentIds()).isEqualTo("20220001、20220002");
        assertThat(certificate.getRecipients()).hasSize(2);
    }

    @Test
    void revokedIssuedCertificatesAreNotReturned() {
        CertificateGrant grant = grant(501L, 900L, null);
        CertificateIssue issue = issue(900L, "revoked");
        CertificateType type = type(1L, 11L, "蓝桥杯", "国家级", 0);
        when(grantMapper.selectList(any())).thenReturn(List.of(grant), List.of());
        when(issueMapper.selectBatchIds(any())).thenReturn(List.of(issue));
        when(typeMapper.selectBatchIds(any())).thenReturn(List.of(type));
        when(issueMemberMapper.selectList(any())).thenReturn(List.of(issueMember(900L, "张三", "20220001")));

        ExternalCertificateListVO result = service.list("示例大学", "20220001",
                ExternalCertificateService.CertificateSource.ISSUED, "https://example.com/api");

        assertThat(result.isRegistered()).isTrue();
        assertThat(result.getTotal()).isZero();
        assertThat(result.getCertificates()).isEmpty();
    }

    @Test
    void returnsNullOnlyWhenStudentAndCertificatesAreBothAbsent() {
        when(userMapper.selectList(any())).thenReturn(List.of());
        when(grantMapper.selectList(any())).thenReturn(List.of());

        ExternalCertificateListVO result = service.list("示例大学", "20229999",
                ExternalCertificateService.CertificateSource.ISSUED, "https://example.com/api");

        assertThat(result).isNull();
    }

    private CertificateGrant grant(Long id, Long issueId, String groupId) {
        CertificateGrant grant = new CertificateGrant();
        grant.setCertificateDownloadId(id);
        grant.setCertificateTypeId(1L);
        grant.setUserId(10L);
        grant.setUserAccount("20220001");
        grant.setRealName("张三");
        grant.setSchoolName("示例大学");
        grant.setIssueId(issueId);
        grant.setGroupId(groupId);
        return grant;
    }

    private CertificateIssue issue(Long id, String status) {
        CertificateIssue issue = new CertificateIssue();
        issue.setIssueId(id);
        issue.setCertificateTypeId(1L);
        issue.setCertificateNo("CERT-001");
        issue.setCertificateKind(0);
        issue.setLevelScope("国家级");
        issue.setAwardName("一等奖");
        issue.setIssueDate(LocalDate.of(2026, 5, 20));
        issue.setStatus(status);
        return issue;
    }

    private CertificateType type(Long typeId, Long levelId, String name, String scope, int team) {
        CertificateType type = new CertificateType();
        type.setCertificateTypeId(typeId);
        type.setTypeId(levelId);
        type.setTypeName(name);
        type.setLevelScope(scope);
        type.setIsTeam(team);
        type.setTime(LocalDate.of(2026, 5, 20));
        return type;
    }

    private CertificateIssueMember issueMember(Long issueId, String name, String studentId) {
        CertificateIssueMember member = new CertificateIssueMember();
        member.setIssueId(issueId);
        member.setMemberName(name);
        member.setStudentId(studentId);
        member.setSchoolName("示例大学");
        member.setUserId("张三".equals(name) ? 10L : null);
        member.setSortOrder(0);
        return member;
    }

    private CertificateVerify verify(Long id) {
        CertificateVerify verify = new CertificateVerify();
        verify.setCertificateVerifyId(id);
        verify.setUserId(10L);
        verify.setLevelId(11L);
        verify.setCategoryId(20L);
        verify.setEventName("ACM-ICPC 校赛");
        verify.setStatus("approved");
        verify.setFileId(88L);
        verify.setTime(LocalDate.of(2026, 4, 1));
        verify.setIsTeam(0);
        verify.setAdvisor("王老师");
        verify.setSubProjectName("校赛");
        return verify;
    }

    private CertificateMember verifiedMember(Long verifyId) {
        CertificateMember member = new CertificateMember();
        member.setMemberId(1L);
        member.setCertificateVerifyId(verifyId);
        member.setUserId(10L);
        member.setName("张三");
        member.setStudentId("20220001");
        member.setSchoolName("示例大学");
        member.setSortOrder(0);
        return member;
    }
}
