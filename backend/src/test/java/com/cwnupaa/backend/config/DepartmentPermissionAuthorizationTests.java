package com.cwnupaa.backend.config;

import com.cwnupaa.backend.controller.AdminPermissionsController;
import com.cwnupaa.backend.entity.AdminPermissions;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper.DepartmentPermissionSource;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.AccountSecurityService;
import com.cwnupaa.backend.service.AuthStateChangeService;
import com.cwnupaa.backend.service.SecurityAuditService;
import com.cwnupaa.backend.utils.PermissionGrants;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DepartmentPermissionAuthorizationTests {
    private static final String POLICY = """
            {"技术部":["manage_contest","manage_notice","manage_permission"],"办公室":["manage_notice","manage_oj"]}
            """;

    private final LoginInterceptor interceptor = new LoginInterceptor();
    private final AdminPermissionsMapper permissions = mock(AdminPermissionsMapper.class);
    private final AccountSecurityService accountSecurity = mock(AccountSecurityService.class);
    private final Users user = new Users();
    private final MockHttpSession session = new MockHttpSession();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(interceptor, "adminPermissionsMapper", permissions);
        ReflectionTestUtils.setField(interceptor, "accountSecurityService", accountSecurity);
        ReflectionTestUtils.setField(interceptor, "authStateChangeService", mock(AuthStateChangeService.class));
        user.setUserId(5L);
        user.setUserAccount("member");
        user.setRole("department");
        user.setAccountStatus("normal");
        when(accountSecurity.validateSession(any())).thenReturn(user);
        var profile = new UserProfileVO();
        profile.setUserId(user.getUserId());
        profile.setRole(user.getRole());
        profile.setAccountStatus(user.getAccountStatus());
        session.setAttribute("user", profile);
    }

    @Test
    void mergesDepartmentsAndPersonalRightsWithoutDelegatingReservedPermission() {
        var personal = new AdminPermissions();
        personal.setPermissions("[\"manage_notice\",\"manage_training\"]");
        when(permissions.selectOne(any())).thenReturn(personal);
        when(permissions.selectCurrentDepartmentSources(5L)).thenReturn(List.of(
                new DepartmentPermissionSource(" 技术部 ", POLICY), new DepartmentPermissionSource("办公室", POLICY)));

        var grants = PermissionGrants.details(permissions, 5L, "department", "member");
        assertThat(grants.directPermissions()).containsExactly("manage_notice", "manage_training");
        assertThat(grants.inheritedPermissions()).containsExactly("manage_contest", "manage_notice", "manage_oj");
        assertThat(grants.effectivePermissions()).containsExactly("manage_notice", "manage_training", "manage_contest", "manage_oj");
        assertThat(grants.departments()).containsExactly("技术部", "办公室");
    }

    @Test
    void authorizesLiveDepartmentRightsAndDropsThemInTheSameSessionAfterRevocation() throws Exception {
        when(permissions.selectCurrentDepartmentSources(5L))
                .thenReturn(List.of(new DepartmentPermissionSource("技术部", POLICY)));
        var contestRequest = request("GET", "/leaderboard/admin/7/resolver/participants");
        assertThat(interceptor.preHandle(contestRequest, new MockHttpServletResponse(), new Object())).isTrue();
        var fresh = (UserProfileVO) contestRequest.getAttribute("user");
        assertThat(fresh.getPermissions()).contains("manage_contest");

        when(permissions.selectCurrentDepartmentSources(5L)).thenReturn(List.of());
        var denied = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/leaderboard/admin/7/resolver/participants"), denied, new Object()))
                .isFalse();
        assertThat(denied.getStatus()).isEqualTo(403);
    }

    @Test
    void ordinaryAdminCanReceiveCertificateIssuanceDirectlyAndThroughItsDepartment() throws Exception {
        user.setRole("stu_admin");
        var controller = new AdminPermissionsController();
        var userMapper = mock(UserMapper.class);
        when(userMapper.selectOne(any())).thenReturn(user);
        ReflectionTestUtils.setField(controller, "adminPermissionsMapper", permissions);
        ReflectionTestUtils.setField(controller, "userMapper", userMapper);
        ReflectionTestUtils.setField(controller, "accountSecurityService", accountSecurity);
        ReflectionTestUtils.setField(controller, "authStateChangeService", mock(AuthStateChangeService.class));
        ReflectionTestUtils.setField(controller, "securityAuditService", mock(SecurityAuditService.class));
        var root = new UserProfileVO();
        root.setUserId(1L);
        root.setUserAccount("admin");
        root.setRole("supper_admin");
        root.setAccountStatus("normal");
        var grantRequest = new MockHttpServletRequest();
        grantRequest.setAttribute("user", root);

        assertThat(controller.setPermissions(Map.of("userId", 5L,
                "permissions", List.of("manage_cert_grant", "manage_api")), grantRequest).getCode()).isEqualTo(200);
        verify(permissions).insert(argThat((AdminPermissions row) -> row != null
                && "[\"manage_cert_grant\"]".equals(row.getPermissions())));

        var direct = new AdminPermissions();
        direct.setPermissions("[\"manage_cert_grant\"]");
        when(permissions.selectOne(any())).thenReturn(direct);
        assertThat(interceptor.preHandle(request("GET", "/certificate/grant/template/list"),
                new MockHttpServletResponse(), new Object())).isTrue();
        var deniedDirectReview = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/certificate/admin/list"), deniedDirectReview, new Object())).isFalse();
        assertThat(deniedDirectReview.getStatus()).isEqualTo(403);

        when(permissions.selectOne(any())).thenReturn(null);
        when(permissions.selectCurrentDepartmentSources(5L)).thenReturn(List.of(
                new DepartmentPermissionSource("技术部", "{\"技术部\":[\"manage_cert_grant\"]}")));
        for (String route : List.of("/certificate/grant/template/preview-image", "/certificate/grant/import/distribute",
                "/certificate/grant/revoke/batch")) {
            assertThat(interceptor.preHandle(request("POST", route), new MockHttpServletResponse(), new Object())).isTrue();
        }
        var restrictedRoutes = List.of("/certificate/admin/audit", "/certificate/admin/level/update-weights",
                "/admin/certificate/stats/list", "/admin/certificate/stats/export");
        for (String route : restrictedRoutes) {
            var denied = new MockHttpServletResponse();
            assertThat(interceptor.preHandle(request("POST", route), denied, new Object())).isFalse();
            assertThat(denied.getStatus()).isEqualTo(403);
        }
        user.setRole("super_admin");
        when(permissions.selectOne(any())).thenReturn(direct);
        for (String route : restrictedRoutes) {
            assertThat(interceptor.preHandle(request("POST", route), new MockHttpServletResponse(), new Object())).isTrue();
        }
        user.setRole("school_admin");
        var denied = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("GET", "/certificate/grant/template/list"), denied, new Object())).isFalse();
        assertThat(denied.getStatus()).isEqualTo(403);
    }

    @Test
    void usesMvcMatchedRouteWhenApplyingCertificateIssuancePermission() throws Exception {
        user.setRole("stu_admin");
        var request = request("GET", "/resolved-request");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/certificate/grant/template/list");
        var response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void schoolAdminKeepsSchoolRoutesButCannotUseWebsitePermissionRoutes() throws Exception {
        user.setRole("school_admin");
        var stale = (UserProfileVO) session.getAttribute("user");
        stale.setPermissions(List.of("manage_permission", "manage_contest"));
        for (String route : List.of("/admin/school-signup/students/list", "/admin/school-signup/certificates",
                "/admin/school-signup/admission-tickets/export")) {
            var request = request("GET", route);
            assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
            assertThat(((UserProfileVO) request.getAttribute("user")).getPermissions()).isEmpty();
        }
        for (String route : List.of("/admin/permission/departments", "/leaderboard/admin/7/resolver/participants")) {
            var response = new MockHttpServletResponse();
            assertThat(interceptor.preHandle(request("GET", route), response, new Object())).isFalse();
            assertThat(response.getStatus()).isEqualTo(403);
        }
        verify(permissions, never()).selectCurrentDepartmentSources(5L);
    }

    private MockHttpServletRequest request(String method, String route) {
        var request = new MockHttpServletRequest(method, route);
        request.setSession(session);
        return request;
    }
}
