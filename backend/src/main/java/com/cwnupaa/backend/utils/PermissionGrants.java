package com.cwnupaa.backend.utils;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.entity.AdminPermissions;
import com.cwnupaa.backend.mapper.AdminPermissionsMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class PermissionGrants {

    public static final List<String> DEPARTMENT_PERMISSIONS = List.of(
            "manage_notice", "manage_training", "manage_category", "manage_contest", "manage_user",
            "manage_user_email", "manage_user_role", "manage_user_status", "manage_oj", "manage_cert_grant");

    public static final List<String> SUPER_ADMIN_PERMISSIONS = List.of(
            "manage_sys", "manage_api", "manage_org", "manage_term", "manage_permission");

    private static final Set<String> DEPARTMENT_ROLES = Set.of("supper_admin", "super_admin", "stu_admin", "department");
    private static final Pattern EDGE_SPACES = Pattern.compile("(?U)^[\\s\\uFEFF]+|[\\s\\uFEFF]+$");
    private static final ObjectMapper JSON = new ObjectMapper();

    private PermissionGrants() { }

    public record Details(List<String> directPermissions, List<String> inheritedPermissions,
                          List<String> effectivePermissions, List<String> departments) { }

    public static boolean isSuperAdmin(String role) {
        return "supper_admin".equals(role) || "super_admin".equals(role);
    }

    public static boolean inheritsDepartments(String role) {
        return role != null && DEPARTMENT_ROLES.contains(role);
    }

    public static String normalizeDepartment(String department) {
        return department == null ? "" : EDGE_SPACES.matcher(department).replaceAll("");
    }

    public static List<String> direct(AdminPermissionsMapper mapper, Long userId) {
        if (userId == null) return List.of();
        AdminPermissions row = mapper.selectOne(new QueryWrapper<AdminPermissions>().eq("user_id", userId));
        if (row == null || !StringUtils.hasText(row.getPermissions())) return List.of();
        try {
            List<String> values = JSON.readValue(row.getPermissions(), new TypeReference<>() { });
            return values == null ? List.of() : values.stream().filter(StringUtils::hasText).toList();
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    public static List<String> effective(AdminPermissionsMapper mapper, Long userId, String role, String account) {
        return details(mapper, userId, role, account).effectivePermissions();
    }

    public static Details details(AdminPermissionsMapper mapper, Long userId, String role, String account) {
        if (userId == null || "school_admin".equals(role)) return new Details(List.of(), List.of(), List.of(), List.of());

        List<String> direct = direct(mapper, userId);
        Set<String> departments = new LinkedHashSet<>();
        Set<String> inherited = new LinkedHashSet<>();
        if (inheritsDepartments(role)) {
            List<AdminPermissionsMapper.DepartmentPermissionSource> sources = mapper.selectCurrentDepartmentSources(userId);
            Map<String, List<String>> policy = sources.isEmpty() ? Map.of() : readPolicy(sources.getFirst().policyJson());
            for (var source : sources) {
                String department = normalizeDepartment(source.department());
                if (department.isEmpty() || !departments.add(department)) continue;
                inherited.addAll(policy.getOrDefault(department, List.of()));
            }
        }

        Set<String> effective = new LinkedHashSet<>(direct);
        effective.addAll(inherited);
        if ("admin".equals(account) && isSuperAdmin(role)) effective.add("manage_permission");
        else effective.remove("manage_permission");
        return new Details(direct, List.copyOf(inherited), List.copyOf(effective), List.copyOf(departments));
    }

    public static Map<String, List<String>> readPolicy(String json) {
        Map<String, List<String>> policy = new LinkedHashMap<>();
        if (!StringUtils.hasText(json)) return policy;
        try {
            Map<String, List<String>> stored = JSON.readValue(json, new TypeReference<>() { });
            if (stored == null) return policy;
            stored.forEach((department, items) -> {
                if (items == null) return;
                List<String> allowed = new ArrayList<>();
                for (String item : items) {
                    if (item != null && DEPARTMENT_PERMISSIONS.contains(item) && !allowed.contains(item)) allowed.add(item);
                }
                if (!allowed.isEmpty()) policy.put(department, allowed);
            });
        } catch (JsonProcessingException e) {
            return new LinkedHashMap<>();
        }
        return policy;
    }
}
