package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.AssociationMember;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper.DepartmentPermissionScope;
import com.cwnupaa.backend.mapper.AssociationMemberMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.DepartmentPermissionService.DepartmentUpdate;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DepartmentPermissionServiceTests {
    private static final String TERM = "2026-2027学年";
    private final AdminPermissionsMapper permissions = mock(AdminPermissionsMapper.class);
    private final AssociationMemberMapper members = mock(AssociationMemberMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final AuthStateChangeService authState = mock(AuthStateChangeService.class);
    private final SecurityAuditService audit = mock(SecurityAuditService.class);
    private final DepartmentPermissionService service = new DepartmentPermissionService(permissions, members, users,
            authState, audit, new ObjectMapper());

    @Test
    void nonRootCannotWriteEvenWithPermissionManagementInTheSession() {
        var delegatedAdmin = actor("delegate", "supper_admin");
        delegatedAdmin.setPermissions(List.of("manage_permission"));
        assertThat(service.set(new DepartmentUpdate(TERM, "技术部", List.of("manage_oj")), delegatedAdmin).getCode())
                .isEqualTo(403);
        verifyNoInteractions(permissions, authState, audit);
    }

    @Test
    void acceptsCurrentDepartmentAndNotifiesOnlyEligibleLinkedUsers() {
        roster();
        when(permissions.lockDepartmentPermissionScope()).thenReturn(new DepartmentPermissionScope(null, "{}"));
        when(permissions.updateDepartmentPermissionScope(anyString(), anyString())).thenReturn(1);

        var saved = service.set(new DepartmentUpdate(TERM, "　技术部 ", List.of("manage_oj", "manage_cert_grant", "manage_oj")), root());

        assertThat(saved.getCode()).isEqualTo(200);
        verify(permissions).updateDepartmentPermissionScope(TERM, "{\"技术部\":[\"manage_oj\",\"manage_cert_grant\"]}");
        verify(authState).notifyChanged(11L);
        verify(authState, never()).notifyChanged(12L);
        verify(authState, never()).notifyChanged(13L);
        verify(audit).record(1L, 1L, "department-permission-update", List.of("term", "department", "permissions"));
    }

    @Test
    void departmentReadoutCountsUniqueEligibleAccountsAndHidesStaleGrants() {
        roster();
        when(permissions.selectDepartmentPermissionScope())
                .thenReturn(new DepartmentPermissionScope("2025-2026学年", "{\"技术部\":[\"manage_oj\"]}"));

        var result = service.list();

        assertThat(result.term()).isEqualTo(TERM);
        assertThat(result.departments()).containsExactly(new DepartmentPermissionService.DepartmentGrant("技术部", List.of(), 1));
    }

    @Test
    void staleRosterTermAndProtectedCapabilityDoNotWrite() {
        when(permissions.selectLatestAssociationTerm()).thenReturn(TERM);
        assertThat(service.set(new DepartmentUpdate("2025-2026学年", "技术部", List.of("manage_oj")), root()).getCode())
                .isEqualTo(409);
        assertThat(service.set(new DepartmentUpdate(TERM, "技术部", List.of("manage_permission")), root()).getCode())
                .isNotEqualTo(200);
        assertThat(service.set(new DepartmentUpdate(TERM, "技术部", List.of("manage_sys")), root()).getCode())
                .isNotEqualTo(200);
        verify(permissions, never()).updateDepartmentPermissionScope(any(), anyString());
        verifyNoInteractions(authState, audit);
    }

    @Test
    void changingCurrentTermClearsGrantsAndRefreshesFormerMembers() {
        roster();
        when(permissions.updateDepartmentPermissionScope(anyString(), anyString())).thenReturn(1);
        var oldScope = new DepartmentPermissionScope("2025-2026学年", "{\"技术部\":[\"manage_oj\"]}");

        assertThat(service.canChangeMembership(oldScope, actor("delegate", "super_admin"))).isFalse();
        assertThat(service.canChangeMembership(oldScope, root())).isTrue();
        service.membershipChanged(oldScope, Set.of(11L));

        verify(permissions).updateDepartmentPermissionScope(TERM, "{}");
        verify(authState).notifyChanged(11L);
        verify(authState, never()).notifyChanged(12L);
    }

    private void roster() {
        when(permissions.selectLatestAssociationTerm()).thenReturn(TERM);
        when(members.selectList(any())).thenReturn(List.of(member(11L), member(11L), member(12L), member(13L), member(null)));
        when(users.selectList(any())).thenReturn(List.of(user(11L, "stu_admin"), user(12L, "school_admin"), user(13L, "student")));
    }

    private static AssociationMember member(Long id) {
        var member = new AssociationMember();
        member.setDepartment("技术部");
        member.setUserId(id);
        return member;
    }

    private static Users user(long id, String role) {
        var user = new Users();
        user.setUserId(id);
        user.setRole(role);
        user.setAccountStatus("normal");
        return user;
    }

    private static UserProfileVO actor(String account, String role) {
        var user = new UserProfileVO();
        user.setUserId(1L);
        user.setUserAccount(account);
        user.setRole(role);
        user.setAccountStatus("normal");
        return user;
    }

    private static UserProfileVO root() { return actor("admin", "supper_admin"); }
}
