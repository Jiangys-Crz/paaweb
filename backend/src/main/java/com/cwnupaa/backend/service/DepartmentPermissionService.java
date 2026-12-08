package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.AssociationMember;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper.DepartmentPermissionScope;
import com.cwnupaa.backend.mapper.AssociationMemberMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.utils.PermissionGrants;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.vo.UserProfileVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
public class DepartmentPermissionService {
    private final AdminPermissionsMapper permissions;
    private final AssociationMemberMapper members;
    private final UserMapper users;
    private final AuthStateChangeService authState;
    private final SecurityAuditService audit;
    private final ObjectMapper json;

    public DepartmentPermissionService(AdminPermissionsMapper permissions, AssociationMemberMapper members, UserMapper users,
                                       AuthStateChangeService authState, SecurityAuditService audit, ObjectMapper json) {
        this.permissions = permissions;
        this.members = members;
        this.users = users;
        this.authState = authState;
        this.audit = audit;
        this.json = json;
    }

    public record DepartmentGrant(String department, List<String> permissions, int memberCount) { }

    public record DepartmentList(String term, List<DepartmentGrant> departments) { }

    public record DepartmentUpdate(String term, String department, List<String> permissions) { }

    public DepartmentList list() {
        String term = permissions.selectLatestAssociationTerm();
        if (term == null) return new DepartmentList(null, List.of());
        Map<String, Set<Long>> departments = membersByDepartment(term);
        Map<String, List<String>> policy = policyForTerm(permissions.selectDepartmentPermissionScope(), term);
        policy.keySet().forEach(department -> departments.putIfAbsent(department, new LinkedHashSet<>()));

        Set<Long> memberIds = departments.values().stream().flatMap(Collection::stream).collect(Collectors.toSet());
        Set<Long> eligible = eligibleUsers(memberIds);
        List<DepartmentGrant> grants = new ArrayList<>();
        departments.forEach((department, ids) -> grants.add(new DepartmentGrant(department,
                policy.getOrDefault(department, List.of()), (int) ids.stream().filter(eligible::contains).count())));
        return new DepartmentList(term, grants);
    }

    @Transactional(rollbackFor = Exception.class)
    public Result<String> set(DepartmentUpdate update, UserProfileVO actor) {
        if (!SecurityUtils.isRoot(actor) || !SecurityUtils.hasPermission(actor, "manage_permission")) {
            return Result.error(403, "只有内置管理员可以设置部门权限");
        }
        if (update == null || update.permissions() == null) return Result.error("请选择部门权限");
        if (update.permissions().stream().anyMatch(permission -> permission == null || !PermissionGrants.DEPARTMENT_PERMISSIONS.contains(permission))) {
            return Result.error("部门权限中包含不允许的权限");
        }
        DepartmentPermissionScope scope = lockRoster();
        String term = permissions.selectLatestAssociationTerm();
        if (term == null || !term.equals(update.term())) return Result.error(409, "协会干部学年已变化，请刷新后重试");
        String department = PermissionGrants.normalizeDepartment(update.department());
        Map<String, Set<Long>> departments = membersByDepartment(term);
        Map<String, List<String>> policy = policyForTerm(scope, term);
        if (department.isEmpty() || (!departments.containsKey(department) && !policy.containsKey(department))) {
            return Result.error("当前学年不存在该部门");
        }
        List<String> next = update.permissions().stream().distinct().toList();
        if (next.isEmpty()) policy.remove(department);
        else policy.put(department, next);
        writePolicy(term, policy);
        audit.record(actor.getUserId(), actor.getUserId(), "department-permission-update", List.of("term", "department", "permissions"));
        eligibleUsers(departments.getOrDefault(department, Set.of())).forEach(authState::notifyChanged);
        return Result.success("部门权限设置成功");
    }

    /** The policy row serializes permission-bearing changes to the roster and its department grants. */
    public DepartmentPermissionScope lockRoster() {
        return permissions.lockDepartmentPermissionScope();
    }

    public boolean canChangeMembership(DepartmentPermissionScope scope, UserProfileVO actor) {
        return SecurityUtils.isRoot(actor) || scope == null || PermissionGrants.readPolicy(scope.permissions()).isEmpty();
    }

    public void membershipChanged(DepartmentPermissionScope scope, Set<Long> changedUsers) {
        if (scope == null || PermissionGrants.readPolicy(scope.permissions()).isEmpty()) return;
        Set<Long> notify = new LinkedHashSet<>(changedUsers);
        String term = permissions.selectLatestAssociationTerm();
        if (!Objects.equals(scope.term(), term)) {
            membersByDepartment(scope.term()).values().forEach(notify::addAll);
            // Returning to a prior roster term requires an explicit new assignment.
            writePolicy(term, Map.of());
        }
        eligibleUsers(notify).forEach(authState::notifyChanged);
    }

    private Map<String, List<String>> policyForTerm(DepartmentPermissionScope scope, String term) {
        return PermissionGrants.readPolicy(scope != null && term.equals(scope.term()) ? scope.permissions() : null);
    }

    private void writePolicy(String term, Map<String, List<String>> policy) {
        try {
            if (permissions.updateDepartmentPermissionScope(term, json.writeValueAsString(policy)) != 1) {
                throw new IllegalStateException("部门权限配置尚未初始化");
            }
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存部门权限", e);
        }
    }

    private Map<String, Set<Long>> membersByDepartment(String term) {
        Map<String, Set<Long>> departments = new TreeMap<>();
        if (term == null) return departments;
        for (AssociationMember member : members.selectList(new QueryWrapper<AssociationMember>()
                .select("department", "user_id").eq("term", term))) {
            String name = PermissionGrants.normalizeDepartment(member.getDepartment());
            if (name.isEmpty()) continue;
            Set<Long> ids = departments.computeIfAbsent(name, ignored -> new LinkedHashSet<>());
            if (member.getUserId() != null) ids.add(member.getUserId());
        }
        return departments;
    }

    private Set<Long> eligibleUsers(Set<Long> ids) {
        if (ids.isEmpty()) return Set.of();
        return users.selectList(new QueryWrapper<Users>().select("user_id", "role", "account_status").in("user_id", ids))
                .stream().filter(user -> PermissionGrants.inheritsDepartments(user.getRole()) && "normal".equals(user.getAccountStatus()))
                .map(Users::getUserId).collect(Collectors.toSet());
    }
}
