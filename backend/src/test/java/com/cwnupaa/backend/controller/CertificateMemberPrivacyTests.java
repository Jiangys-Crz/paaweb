package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cwnupaa.backend.dto.CertificateVerifyDTO;
import com.cwnupaa.backend.entity.CertificateMember;
import com.cwnupaa.backend.entity.CertificateVerify;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.CertificateMemberMapper;
import com.cwnupaa.backend.mapper.CertificateVerifyMapper;
import com.cwnupaa.backend.service.CertificateIdentityService;
import com.cwnupaa.backend.service.CertificateReviewService;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.vo.CertificateVerifyVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class CertificateMemberPrivacyTests {
    private final CertificateController controller = new CertificateController();
    private final CertificateIdentityService identities = mock(CertificateIdentityService.class);
    private final CertificateVerifyMapper certificates = mock(CertificateVerifyMapper.class);
    private final CertificateMemberMapper members = mock(CertificateMemberMapper.class);
    private final CertificateReviewService reviews = mock(CertificateReviewService.class);

    @BeforeEach void setUp() {
        ReflectionTestUtils.setField(controller, "certificateIdentityService", identities);
        ReflectionTestUtils.setField(controller, "certificateVerifyMapper", certificates);
        ReflectionTestUtils.setField(controller, "certificateMemberMapper", members);
        ReflectionTestUtils.setField(controller, "certificateReviews", reviews);
        ReflectionTestUtils.setField(controller, "fileAccessPolicy", mock(FileAccessPolicy.class));
        Users applicant = new Users();
        applicant.setUserId(1L);
        applicant.setRealName("申请人");
        applicant.setNumberId("00101");
        when(identities.verifiedUser(1L)).thenReturn(applicant);
    }

    private CertificateVerifyDTO teamSubmission() {
        CertificateVerifyDTO input = new CertificateVerifyDTO();
        input.setFileId(5L);
        input.setLevelId(1L);
        input.setCategoryId(1L);
        input.setTermId(1L);
        input.setEventName("团队赛");
        input.setTime(new Date());
        input.setIsTeam(1);
        var internal = new CertificateVerifyDTO.MemberDTO();
        internal.setUserId(9L);
        internal.setName("不采信客户端填写的账号信息");
        internal.setStudentId("00000");
        var external = new CertificateVerifyDTO.MemberDTO();
        external.setName("手填队员");
        external.setStudentId("00102");
        input.setMembers(List.of(internal, external));
        return input;
    }

    @Test void independentMembersUseVerifiedIdentityAndManualRecipientsRemainUnbound() {
        Users teammate = new Users();
        teammate.setUserId(9L);
        teammate.setRealName("获奖队员");
        teammate.setNumberId("00109");
        when(identities.verifiedUser(9L)).thenReturn(teammate);
        when(identities.schoolName(teammate)).thenReturn("测试学校");
        when(certificates.insert(any(CertificateVerify.class))).thenAnswer(invocation -> {
            invocation.<CertificateVerify>getArgument(0).setCertificateVerifyId(51L);
            return 1;
        });

        assertThat(controller.submit(teamSubmission(), 1L).getCode()).isEqualTo(200);
        var saved = ArgumentCaptor.forClass(CertificateMember.class);
        verify(members, times(3)).insert(saved.capture());
        assertThat(saved.getAllValues()).extracting(CertificateMember::getUserId).containsExactly(1L, 9L, null);
        var linked = saved.getAllValues().get(1);
        assertThat(List.of(linked.getName(), linked.getStudentId(), linked.getSchoolName()))
                .containsExactly("获奖队员", "00109", "测试学校");
        verify(reviews).queue(51L);
    }

    @Test void unavailableMemberCannotBeSubmittedAsAnInternalAccount() {
        assertThat(controller.submit(teamSubmission(), 1L).getCode()).isNotEqualTo(200);
        verifyNoInteractions(certificates, members, reviews);
    }

    @Test void myListPreservesLinkedAccountForEditingWithoutDisclosingItsStudentNumber() {
        var row = new CertificateVerify();
        row.setCertificateVerifyId(51L);
        row.setUserId(1L);
        var own = new CertificateMember();
        own.setUserId(1L);
        own.setStudentId("00101");
        var linked = new CertificateMember();
        linked.setUserId(9L);
        linked.setStudentId("00109");
        var manual = new CertificateMember();
        manual.setStudentId("00102");
        when(members.selectList(any())).thenReturn(List.of(own, linked, manual));
        var page = new Page<CertificateVerify>();
        page.setRecords(List.of(row));
        when(certificates.selectMyCertificates(any(), eq(1L))).thenReturn(page);

        var result = controller.getMyList(1L, 1, 10).getData().getRecords().getFirst().getMembers();
        assertThat(result).extracting(CertificateVerifyVO.MemberVO::getUserId).containsExactly(1L, 9L, null);
        assertThat(result).extracting(CertificateVerifyVO.MemberVO::getStudentId).containsExactly("00101", null, "00102");
    }
}
