package com.cwnupaa.backend.controller;

import com.cwnupaa.backend.service.QqAvatarService;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.AssociationMember;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AssociationMemberMapper;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.UniversityMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.AuthStateChangeService;
import com.cwnupaa.backend.service.DepartmentPermissionService;
import com.cwnupaa.backend.service.FileAccessPolicy;
import com.cwnupaa.backend.utils.PermissionGrants;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.utils.StudentNumberValidator;
import com.cwnupaa.backend.vo.AssociationMemberVO;
import com.cwnupaa.backend.vo.UserProfileVO;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/association-member")
public class AssociationMemberController {

    private static final int LABEL_MAX_LENGTH = 50;
    private static final String MEMBERSHIP_DENIED = "当前已配置部门权限，只有内置管理员可以调整部门归属或干部学年";

    @Autowired
    private FileAccessPolicy fileAccessPolicy;

    @Autowired
    private AssociationMemberMapper associationMemberMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private UniversityMapper universityMapper;

    @Autowired
    private FileSystemMapper fileSystemMapper;

    @Autowired
    private AuthStateChangeService authStateChangeService;

    @Autowired
    private DepartmentPermissionService departmentPermissionService;

    @GetMapping("/list")
    public Result<List<AssociationMemberVO>> list(@RequestParam(required = false) String term) {
        QueryWrapper<AssociationMember> queryWrapper = new QueryWrapper<>();
        if (StringUtils.hasText(term)) {
            queryWrapper.eq("term", term);
        }
        queryWrapper.orderByAsc("sort_order").orderByAsc("member_id");
        List<AssociationMember> list = associationMemberMapper.selectList(queryWrapper);
        if (list.isEmpty()) return Result.success(List.of());

        Set<Long> fallbackUserIds = list.stream()
                .filter(member -> !StringUtils.hasText(member.getRealName()) || member.getAvatarFileId() == null
                        || !StringUtils.hasText(member.getIntroduction()))
                .map(AssociationMember::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Users> fallbackUsers = fallbackUserIds.isEmpty() ? Collections.emptyMap() : userMapper.selectList(new QueryWrapper<Users>()
                        .select("user_id", "real_name", "avatar_file_id", "avatar_source", "introduce").in("user_id", fallbackUserIds)).stream()
                .collect(Collectors.toMap(Users::getUserId, Function.identity()));
        List<AssociationMemberVO> voList = new ArrayList<>(list.size());
        Set<Long> avatarIds = new HashSet<>();
        for (AssociationMember member : list) {
            AssociationMemberVO vo = new AssociationMemberVO();
            vo.setMemberId(member.getMemberId());
            vo.setTerm(member.getTerm());
            vo.setDepartment(normalizeLabel(member.getDepartment()));
            vo.setUserId(member.getUserId());
            vo.setSchoolName(member.getSchoolName());
            vo.setNumberId(member.getNumberId());
            vo.setPosition(normalizeLabel(member.getPosition()));
            vo.setSortOrder(member.getSortOrder());

            String realName = member.getRealName();
            Long avatarFileId = member.getAvatarFileId();
            String introduction = member.getIntroduction();

            Users user = fallbackUsers.get(member.getUserId());
            if (user != null) {
                if (!StringUtils.hasText(realName)) realName = user.getRealName();
                if (avatarFileId == null && QqAvatarService.usesQq(user)) vo.setAvatarUrl(QqAvatarService.url(user));
                else if (avatarFileId == null) avatarFileId = user.getAvatarFileId();
                if (!StringUtils.hasText(introduction)) introduction = user.getIntroduce();
            }

            vo.setRealName(realName);
            vo.setAvatarFileId(avatarFileId);
            vo.setIntroduction(introduction);

            if (avatarFileId != null) avatarIds.add(avatarFileId);
            voList.add(vo);
        }
        if (!avatarIds.isEmpty()) {
            Map<Long, FileSystem> avatars = fileSystemMapper.selectList(new QueryWrapper<FileSystem>()
                            .select("file_id", "url").in("file_id", avatarIds)).stream()
                    .collect(Collectors.toMap(FileSystem::getFileId, Function.identity()));
            for (AssociationMemberVO vo : voList) {
                FileSystem avatar = avatars.get(vo.getAvatarFileId());
                if (avatar != null) vo.setAvatarUrl("/api" + avatar.getUrl());
            }
        }
        return Result.success(voList);
    }

    @GetMapping("/terms")
    public Result<List<String>> getTerms() {
        QueryWrapper<AssociationMember> queryWrapper = new QueryWrapper<>();
        queryWrapper.select("DISTINCT term");
        List<AssociationMember> list = associationMemberMapper.selectList(queryWrapper);
        List<String> terms = list.stream()
                .map(AssociationMember::getTerm)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        return Result.success(terms);
    }

    @PostMapping("/add")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> add(@RequestBody AssociationMember member, HttpServletRequest request) {
        UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }
        if (member == null) {
            return Result.error("请求参数不能为空");
        }
        String error = prepareMember(member, user);
        if (error != null) return Result.error(error);

        var permissionScope = departmentPermissionService.lockRoster();
        if (!departmentPermissionService.canChangeMembership(permissionScope, user)) return Result.error(403, MEMBERSHIP_DENIED);
        member.setCreateTime(LocalDateTime.now());
        associationMemberMapper.insert(member);
        departmentPermissionService.membershipChanged(permissionScope, associatedUsers(member.getUserId()));
        return Result.success("添加成功");
    }

    @PostMapping("/batch-import")
    @Transactional(rollbackFor = Exception.class)
    public Result<Map<String, Object>> batchImport(@RequestBody Map<String, Object> payload, HttpServletRequest request) {
        UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }

        String term = payload == null || payload.get("term") == null ? null : payload.get("term").toString();
        String content = payload == null || payload.get("content") == null ? null : payload.get("content").toString();
        boolean preview = payload != null && Boolean.parseBoolean(String.valueOf(payload.getOrDefault("preview", false)));
        if (!StringUtils.hasText(term)) return Result.error("请选择导入学年");
        if (tooLong(term, LABEL_MAX_LENGTH)) return Result.error("学年不能超过 50 个字符");
        if (!StringUtils.hasText(content)) return Result.error("导入内容不能为空");

        var permissionScope = preview ? null : departmentPermissionService.lockRoster();
        if (!preview && !departmentPermissionService.canChangeMembership(permissionScope, user)) {
            return Result.error(403, MEMBERSHIP_DENIED);
        }

        String[] lines = content.split("\\r?\\n");
        int imported = 0;
        int updated = 0;
        int noAccount = 0;
        List<String> errors = new ArrayList<>();
        List<Map<String, String>> failedList = new ArrayList<>();
        List<Map<String, String>> successList = new ArrayList<>();
        Set<Long> changedUsers = new HashSet<>();

        Map<String, Integer> maxSortByDept = new HashMap<>();
        List<AssociationMember> termMembers = associationMemberMapper.selectList(new QueryWrapper<AssociationMember>()
                .select("department", "sort_order").eq("term", term));
        for (AssociationMember member : termMembers) {
            maxSortByDept.merge(normalizeLabel(member.getDepartment()), member.getSortOrder(), Math::max);
        }

        for (int i = 0; i < lines.length; i++) {
            String rawLine = lines[i];
            if (normalizeLabel(rawLine).isEmpty()) continue;

            String[] parts = rawLine.contains("\t") ? rawLine.split("\\t", -1) : normalizeLabel(rawLine).split("(?U)\\s+");
            if (parts.length < 5 || parts.length > 6) {
                recordImportError(errors, failedList, i, rawLine, "格式错误，应为：部门、职位、姓名、学校、学号、排序号（可空）");
                continue;
            }

            String department = normalizeLabel(parts[0]);
            String position = normalizeLabel(parts[1]);
            String realName = normalizeLabel(parts[2]);
            String schoolName = normalizeLabel(parts[3]);
            String numberId = normalizeLabel(parts[4]);
            if (department.isEmpty() || position.isEmpty() || realName.isEmpty() || schoolName.isEmpty() || numberId.isEmpty()) {
                recordImportError(errors, failedList, i, rawLine, "存在空字段");
                continue;
            }
            if (tooLong(department, LABEL_MAX_LENGTH) || tooLong(position, LABEL_MAX_LENGTH)
                    || tooLong(realName, 50) || tooLong(schoolName, 100) || tooLong(numberId, 50)) {
                recordImportError(errors, failedList, i, rawLine, "字段长度超限，学校最多 100 个字符，其余文本字段最多 50 个字符");
                continue;
            }
            String sortText = parts.length == 6 ? normalizeLabel(parts[5]) : "";
            Integer sortOrder = null;
            if (!sortText.isEmpty()) {
                try {
                    sortOrder = Integer.valueOf(sortText);
                } catch (NumberFormatException e) {
                    recordImportError(errors, failedList, i, rawLine, "排序号须为 -2147483648 到 2147483647 之间的整数");
                    continue;
                }
            }

            Users matchedUser = StudentNumberValidator.findByUniversityNameAndNumber(
                    userMapper, universityMapper, schoolName, numberId);
            if (matchedUser != null && !realName.equals(matchedUser.getRealName())) {
                recordImportError(errors, failedList, i, rawLine, "姓名与学校、学号对应的站内用户不一致");
                continue;
            }
            if (matchedUser == null) {
                noAccount++;
            } else if (!preview && !PermissionGrants.isSuperAdmin(matchedUser.getRole()) && !"school_admin".equals(matchedUser.getRole())) {
                matchedUser.setRole("stu_admin");
                userMapper.updateById(matchedUser);
                // 协会干部名单导入会授予 stu_admin，必须立刻同步该用户的在线会话，
                // 否则当事人要重新登录才会拿到管理后台入口。
                authStateChangeService.notifyChanged(matchedUser.getUserId());
            }

            QueryWrapper<AssociationMember> existingQuery = new QueryWrapper<>();
            existingQuery.eq("term", term);
            if (matchedUser != null) {
                existingQuery.eq("user_id", matchedUser.getUserId());
            } else {
                existingQuery.eq("school_name", schoolName)
                        .eq("number_id", numberId);
            }
            AssociationMember member = associationMemberMapper.selectOne(existingQuery.last("limit 1"));

            if (!preview) {
                if (member != null && member.getUserId() != null) changedUsers.add(member.getUserId());
                if (matchedUser != null) changedUsers.add(matchedUser.getUserId());
            }

            boolean isNew = member == null;
            if (isNew) {
                member = new AssociationMember();
                member.setCreateTime(LocalDateTime.now());
            }

            if (sortOrder != null) {
                member.setSortOrder(sortOrder);
            } else if (isNew) {
                int maxSort = maxSortByDept.getOrDefault(department, -1);
                member.setSortOrder(maxSort == Integer.MAX_VALUE ? maxSort : maxSort + 1);
            }
            maxSortByDept.merge(department, member.getSortOrder(), Math::max);

            member.setTerm(term);
            member.setDepartment(department);
            member.setPosition(position);
            member.setUserId(matchedUser == null ? null : matchedUser.getUserId());
            member.setRealName(realName);
            member.setSchoolName(schoolName);
            member.setNumberId(numberId);

            if (isNew) {
                if (!preview) associationMemberMapper.insert(member);
                imported++;
            } else {
                if (!preview) associationMemberMapper.updateById(member);
                updated++;
            }
            successList.add(Map.of(
                    "content", String.join(" / ", department, position, realName, schoolName, numberId, member.getSortOrder().toString()),
                    "reason", isNew ? "将新增干部" : "将更新干部"));
        }

        Map<String, Object> result = new HashMap<>();
        result.put("imported", imported);
        result.put("updated", updated);
        result.put("noAccount", noAccount);
        result.put("errors", errors);
        result.put("success", imported + updated);
        result.put("failure", failedList.size());
        result.put("successList", successList);
        result.put("failedList", failedList);
        if (!preview && imported + updated != 0) departmentPermissionService.membershipChanged(permissionScope, changedUsers);
        return Result.success(result);
    }

    @PostMapping("/update")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> update(@RequestBody AssociationMember member, HttpServletRequest request) {
        UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }
        if (member == null || member.getMemberId() == null) {
            return Result.error("成员ID不能为空");
        }
        String error = prepareMember(member, user);
        if (error != null) return Result.error(error);

        var permissionScope = departmentPermissionService.lockRoster();
        AssociationMember previous = associationMemberMapper.selectById(member.getMemberId());
        if (previous == null) return Result.error("成员不存在");
        Long nextUserId = member.getUserId() == null ? previous.getUserId() : member.getUserId();
        boolean membershipChanged = !Objects.equals(previous.getTerm(), member.getTerm())
                || !normalizeLabel(previous.getDepartment()).equals(member.getDepartment())
                || !Objects.equals(previous.getUserId(), nextUserId);
        if (membershipChanged && !departmentPermissionService.canChangeMembership(permissionScope, user)) {
            return Result.error(403, MEMBERSHIP_DENIED);
        }
        associationMemberMapper.updateById(member);
        if (membershipChanged) {
            departmentPermissionService.membershipChanged(permissionScope, associatedUsers(previous.getUserId(), nextUserId));
        }
        return Result.success("修改成功");
    }

    @PostMapping("/delete/{id}")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> delete(@PathVariable Long id, HttpServletRequest request) {
        UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }
        var permissionScope = departmentPermissionService.lockRoster();
        if (!departmentPermissionService.canChangeMembership(permissionScope, user)) return Result.error(403, MEMBERSHIP_DENIED);
        AssociationMember previous = associationMemberMapper.selectById(id);
        if (associationMemberMapper.deleteById(id) > 0 && previous != null) {
            departmentPermissionService.membershipChanged(permissionScope, associatedUsers(previous.getUserId()));
        }
        return Result.success("删除成功");
    }

    @PostMapping("/swap/{id1}/{id2}")
    @Transactional(rollbackFor = Exception.class)
    public Result<String> swap(@PathVariable Long id1, @PathVariable Long id2, HttpServletRequest request) {
        UserProfileVO user = SecurityUtils.currentUser(request);
        if (!fileAccessPolicy.hasPermission(user, "manage_sys")) {
            return Result.error("无权限操作系统管理");
        }
        AssociationMember m1 = associationMemberMapper.selectById(id1);
        AssociationMember m2 = associationMemberMapper.selectById(id2);
        if (m1 == null || m2 == null) {
            return Result.error("成员不存在");
        }
        String department = normalizeLabel(m1.getDepartment());
        if (!m1.getTerm().equals(m2.getTerm()) || !department.equals(normalizeLabel(m2.getDepartment()))) {
            return Result.error("不能跨学年或跨部门进行排序交换");
        }

        List<AssociationMember> allMembers = new ArrayList<>(associationMemberMapper
                .selectList(new QueryWrapper<AssociationMember>().eq("term", m1.getTerm())
                        .orderByAsc("sort_order", "member_id"))
                .stream()
                .filter(member -> department.equals(normalizeLabel(member.getDepartment())))
                .toList());

        int index1 = -1;
        int index2 = -1;
        for (int i = 0; i < allMembers.size(); i++) {
            if (allMembers.get(i).getMemberId().equals(id1)) {
                index1 = i;
            }
            if (allMembers.get(i).getMemberId().equals(id2)) {
                index2 = i;
            }
        }

        if (index1 == -1 || index2 == -1) {
            return Result.error("成员在当前部门下未找到");
        }

        List<Integer> originalSlots = allMembers.stream().map(AssociationMember::getSortOrder).toList();
        Collections.swap(allMembers, index1, index2);
        // 排序号相同时按成员 ID 升序显示。为 ID 倒序的位置留出一个排序号，避免超过整数上界。
        int[] maxSortAtIndex = new int[allMembers.size()];
        int maxSort = Integer.MAX_VALUE;
        for (int i = allMembers.size() - 1; i >= 0; i--) {
            maxSortAtIndex[i] = maxSort;
            if (i > 0 && allMembers.get(i - 1).getMemberId() > allMembers.get(i).getMemberId()) maxSort--;
        }

        int previousSort = Integer.MIN_VALUE;
        long previousId = Long.MIN_VALUE;
        for (int i = 0; i < allMembers.size(); i++) {
            AssociationMember member = allMembers.get(i);
            int minSort = previousSort + (previousId > member.getMemberId() ? 1 : 0);
            int sort = Math.clamp(originalSlots.get(i), minSort, maxSortAtIndex[i]);
            previousSort = sort;
            previousId = member.getMemberId();
            if (member.getSortOrder() == sort) continue;
            AssociationMember change = new AssociationMember();
            change.setMemberId(member.getMemberId());
            change.setSortOrder(sort);
            associationMemberMapper.updateById(change);
        }

        return Result.success("排序更新成功");
    }

    private String prepareMember(AssociationMember member, UserProfileVO user) {
        member.setDepartment(normalizeLabel(member.getDepartment()));
        member.setPosition(normalizeLabel(member.getPosition()));
        if (!StringUtils.hasText(member.getTerm())) return "学年不能为空";
        if (member.getDepartment().isEmpty()) return "部门不能为空";
        if (member.getPosition().isEmpty()) return "职位不能为空";
        if (tooLong(member.getTerm(), LABEL_MAX_LENGTH)) return "学年不能超过 50 个字符";
        if (tooLong(member.getDepartment(), LABEL_MAX_LENGTH)) return "部门不能超过 50 个字符";
        if (tooLong(member.getPosition(), LABEL_MAX_LENGTH)) return "职位不能超过 50 个字符";

        String error = fileAccessPolicy.validatePublicFile(member.getAvatarFileId(), user, true);
        if (error == null) error = fileAccessPolicy.validatePublicContent(member.getIntroduction(), user);
        if (error == null && member.getSortOrder() == null) member.setSortOrder(0);
        return error;
    }

    private static String normalizeLabel(String value) {
        return PermissionGrants.normalizeDepartment(value);
    }

    private static Set<Long> associatedUsers(Long... ids) {
        Set<Long> users = new HashSet<>();
        for (Long id : ids) {
            if (id != null) users.add(id);
        }
        return users;
    }

    private static boolean tooLong(String value, int maxLength) {
        return value.codePointCount(0, value.length()) > maxLength;
    }

    private static void recordImportError(List<String> errors, List<Map<String, String>> failedList, int line,
                                          String content, String message) {
        String reason = "第 " + (line + 1) + " 行" + message;
        errors.add(reason);
        failedList.add(Map.of("content", content, "reason", reason));
    }
}
