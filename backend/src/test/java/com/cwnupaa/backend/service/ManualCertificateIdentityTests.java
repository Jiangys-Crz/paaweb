package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.*;
import com.cwnupaa.backend.mapper.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class ManualCertificateIdentityTests {
    private Users verified(Long id) { Users user = new Users();user.setUserId(id);user.setAccountStatus("normal");user.setNumberId("001");user.setRealName("张三");return user; }
    @Test void historicalWrongAndSchoollessMemberBindingsDoNotMatch() {
        CertificateIdentityService identities = spy(new CertificateIdentityService());
        doReturn("学校A").when(identities).schoolName(any());
        Users user = verified(2L);
        CertificateMember member = new CertificateMember();
        member.setUserId(2L); member.setStudentId("001"); member.setName("张三");
        for (String school : new String[]{null,"学校B","学校A"}) {
            member.setSchoolName(school);
            assertThat(identities.ownsMember(user,member)).isEqualTo("学校A".equals(school));
        }
        member.setName("李四");
        assertThat(identities.ownsMember(user,member)).isFalse();
    }
    @Test void manualMemberConfirmationRequiresApprovedOriginalMaterialAndAuditsBinding() {
        CertificateGrantService service = new CertificateGrantService();
        CertificateIdentityService identities = mock(CertificateIdentityService.class);
        Users user = verified(2L);when(identities.verifiedUser(2L)).thenReturn(user);when(identities.matches(user,"学校A","001","张三")).thenReturn(true);
        CertificateMemberMapper members = mock(CertificateMemberMapper.class);CertificateVerifyMapper certificates = mock(CertificateVerifyMapper.class);SecurityAuditService audit = mock(SecurityAuditService.class);
        CertificateMember member = new CertificateMember();member.setMemberId(4L);member.setCertificateVerifyId(8L);member.setName("张三");member.setStudentId("001");when(members.selectOne(any())).thenReturn(member);
        CertificateVerify certificate = new CertificateVerify();certificate.setStatus("pending");when(certificates.selectOne(any())).thenReturn(certificate);
        ReflectionTestUtils.setField(service,"certificateIdentityService",identities);ReflectionTestUtils.setField(service,"certificateMemberMapper",members);ReflectionTestUtils.setField(service,"certificateVerifyMapper",certificates);ReflectionTestUtils.setField(service,"securityAuditService",audit);
        assertThat(service.confirmMemberIdentity(4L,2L,"学校A","001","张三",9L).getCode()).isNotEqualTo(200);verify(members,never()).updateById(any(CertificateMember.class));
        certificate.setStatus("approved");
        assertThat(service.confirmMemberIdentity(4L,2L,"学校A","001","张三",9L).getCode()).isEqualTo(200);assertThat(member.getUserId()).isEqualTo(2L);assertThat(member.getSchoolName()).isEqualTo("学校A");
        verify(audit).record(9L,2L,"certificate_member_identity_confirm:4",List.of("school_name","user_id"));
    }
}
