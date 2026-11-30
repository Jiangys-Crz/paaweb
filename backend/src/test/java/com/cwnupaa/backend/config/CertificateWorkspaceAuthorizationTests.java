package com.cwnupaa.backend.config;

import com.cwnupaa.backend.entity.AdminPermissions;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper;
import com.cwnupaa.backend.service.AccountSecurityService;
import com.cwnupaa.backend.service.AuthStateChangeService;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CertificateWorkspaceAuthorizationTests {
    @ParameterizedTest
    @CsvSource({
            "GET, /certificate/grant/template/list",
            "POST, /certificate/grant/template/preview-image"
    })
    void matchedTemplateRoutesRequireTheCertificateGrant(String method, String route) throws Exception {
        var interceptor = new LoginInterceptor();
        var accountSecurity = mock(AccountSecurityService.class);
        var permissions = mock(AdminPermissionsMapper.class);
        ReflectionTestUtils.setField(interceptor, "accountSecurityService", accountSecurity);
        ReflectionTestUtils.setField(interceptor, "adminPermissionsMapper", permissions);
        ReflectionTestUtils.setField(interceptor, "authStateChangeService", mock(AuthStateChangeService.class));

        var request = new MockHttpServletRequest(method, "/resolved-by-handler-mapping");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route);
        var anonymous = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, anonymous, new Object())).isFalse();
        assertThat(anonymous.getStatus()).isEqualTo(401);

        var dbUser = new Users();
        dbUser.setUserId(2L);
        dbUser.setRole("stu_admin");
        dbUser.setAccountStatus("normal");
        when(accountSecurity.validateSession(any())).thenReturn(dbUser);
        var sessionUser = new UserProfileVO();
        sessionUser.setUserId(2L);
        request.getSession().setAttribute("user", sessionUser);
        var grant = new AdminPermissions();
        grant.setPermissions("[\"manage_contest\"]");
        when(permissions.selectOne(any())).thenReturn(grant);

        var withoutCertificateGrant = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, withoutCertificateGrant, new Object())).isFalse();
        assertThat(withoutCertificateGrant.getStatus()).isEqualTo(403);
        grant.setPermissions("[\"manage_cert_grant\"]");
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
    }
}
