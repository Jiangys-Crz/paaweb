package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.cwnupaa.backend.service.CertificateIdentityService.same;

/**
 * 外部应用按“学校 + 学号”查询学生全部证书。
 *
 * <p>数据由两部分组成：</p>
 * <ul>
 *   <li>官方签发的电子证书（certificate_issue / certificate_grant）；</li>
 *   <li>审核通过的自主认证奖项（certificate_verify）。</li>
 * </ul>
 *
 * <p>接口不返回邮箱、手机号、账号等敏感信息，只返回证书展示所需字段和学生的
 * 学校、学院、专业、行政班级。证书文件通过短期签名链接访问。</p>
 */
@Service
public class ExternalCertificateService {
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int USER_LOOKUP_CHUNK = 500;

    @Autowired private UserMapper userMapper;
    @Autowired private MajorMapper majorMapper;
    @Autowired private SchoolMapper schoolMapper;
    @Autowired private UniversityMapper universityMapper;
    @Autowired private CertificateGrantMapper grantMapper;
    @Autowired private CertificateIssueMapper issueMapper;
    @Autowired private CertificateIssueMemberMapper issueMemberMapper;
    @Autowired private CertificateTypeMapper typeMapper;
    @Autowired private CertificateLevelMapper levelMapper;
    @Autowired private CertificateVerifyMapper verifyMapper;
    @Autowired private CertificateMemberMapper memberMapper;
    @Autowired private ContestCategoryMapper categoryMapper;
    @Autowired private FileSystemMapper fileMapper;
    @Autowired private CertificateIdentityService certificateIdentityService;
    @Autowired private CertificateExternalTokenService tokenService;

    public enum CertificateSource {
        ALL, ISSUED, VERIFIED
    }

    private record Academic(String universityName, String collegeName, String majorName, String className) {
    }

    private record RecipientRaw(String name, String studentId, String schoolName, Long userId) {
    }

    private static final class Draft {
        private final ExternalCertificateVO certificate = new ExternalCertificateVO();
        private final List<RecipientRaw> rawRecipients = new ArrayList<>();
        private LocalDate sortDate;
        private String tokenType;
        private Long tokenId;
        private Long tokenFileId;
    }

    /**
     * @param school       学校（大学）名称，精确匹配证书快照中的学校
     * @param studentId    学号
     * @param source       数据来源筛选
     * @param publicApiBase 生成预览/下载链接使用的 API 根地址，例如 https://example.com/api
     * @return 学生及其全部证书；学校和学号均不存在且没有任何证书时返回 null
     */
    public ExternalCertificateListVO list(String school, String studentId, CertificateSource source,
                                          String publicApiBase) {
        String normalizedSchool = normalize(school);
        String normalizedStudentId = normalize(studentId);
        CertificateSource effectiveSource = source == null ? CertificateSource.ALL : source;
        String apiBase = stripTrailingSlash(publicApiBase);

        AcademicResolver academics = new AcademicResolver();
        Users matchedUser = findMatchedUser(normalizedSchool, normalizedStudentId, academics);

        List<Draft> drafts = new ArrayList<>();
        if (effectiveSource != CertificateSource.VERIFIED) {
            drafts.addAll(issuedDrafts(normalizedSchool, normalizedStudentId, matchedUser));
        }
        if (effectiveSource != CertificateSource.ISSUED) {
            drafts.addAll(verifiedDrafts(normalizedSchool, normalizedStudentId, matchedUser, academics));
        }
        if (matchedUser == null && drafts.isEmpty()) return null;

        Academic selfAcademic = academics.academic(matchedUser);
        enrichRecipients(drafts, academics, matchedUser);
        drafts.sort(this::compareDrafts);

        List<ExternalCertificateVO> certificates = new ArrayList<>(drafts.size());
        for (Draft draft : drafts) {
            applyAcademic(draft.certificate, selfAcademic, normalizedSchool);
            applyRecipients(draft);
            applyFileLinks(draft, apiBase);
            certificates.add(draft.certificate);
        }

        ExternalCertificateListVO result = new ExternalCertificateListVO();
        result.setRegistered(matchedUser != null);
        result.setUniversityName(StringUtils.hasText(selfAcademic == null ? null : selfAcademic.universityName())
                ? selfAcademic.universityName() : normalizedSchool);
        result.setStudentId(normalizedStudentId);
        result.setStudent(toStudent(matchedUser, selfAcademic, normalizedSchool));
        result.setTotal(certificates.size());
        result.setCertificates(certificates);
        return result;
    }

    private Users findMatchedUser(String school, String studentId, AcademicResolver academics) {
        List<Users> users = userMapper.selectList(new QueryWrapper<Users>()
                .eq("number_id", studentId)
                .eq("account_status", "normal")
                .orderByAsc("user_id"));
        academics.ensure(users);
        return users.stream()
                .filter(user -> same(academics.academic(user) == null ? null : academics.academic(user).universityName(), school))
                .findFirst()
                .orElse(null);
    }

    // ---------------------------------------------------------------------
    // 官方签发的电子证书
    // ---------------------------------------------------------------------

    private List<Draft> issuedDrafts(String school, String studentId, Users matchedUser) {
        LinkedHashMap<Long, CertificateGrant> matchingGrants = new LinkedHashMap<>();
        grantMapper.selectList(new QueryWrapper<CertificateGrant>()
                        .eq("school_name", school)
                        .eq("user_account", studentId)
                        .orderByDesc("create_time"))
                .forEach(grant -> matchingGrants.put(grant.getCertificateDownloadId(), grant));
        if (matchedUser != null) {
            grantMapper.selectList(new QueryWrapper<CertificateGrant>()
                            .eq("user_id", matchedUser.getUserId())
                            .orderByDesc("create_time"))
                    .forEach(grant -> matchingGrants.put(grant.getCertificateDownloadId(), grant));
        }
        List<CertificateGrant> grants = matchingGrants.values().stream()
                .filter(grant -> belongsTo(grant, matchedUser, school, studentId))
                .toList();
        if (grants.isEmpty()) return List.of();

        List<CertificateGrant> modern = grants.stream().filter(grant -> grant.getIssueId() != null).toList();
        List<CertificateGrant> legacy = grants.stream().filter(grant -> grant.getIssueId() == null).toList();

        Set<Long> issueIds = modern.stream().map(CertificateGrant::getIssueId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, CertificateIssue> issueMap = loadByIds(issueIds, ids -> issueMapper.selectBatchIds(ids),
                CertificateIssue::getIssueId);

        // 旧版团队证书按 group_id 聚合；证书接收人需要读取同组的全部发放记录。
        Map<Long, CertificateGrant> allGrants = new LinkedHashMap<>(matchingGrants);
        Set<String> groupIds = legacy.stream().map(CertificateGrant::getGroupId)
                .filter(StringUtils::hasText).collect(Collectors.toCollection(LinkedHashSet::new));
        if (!groupIds.isEmpty()) {
            grantMapper.selectList(new QueryWrapper<CertificateGrant>().in("group_id", groupIds))
                    .forEach(grant -> allGrants.put(grant.getCertificateDownloadId(), grant));
        }
        Map<String, List<CertificateGrant>> grantsByGroup = allGrants.values().stream()
                .filter(grant -> StringUtils.hasText(grant.getGroupId()))
                .collect(Collectors.groupingBy(this::legacyGroupKey, LinkedHashMap::new, Collectors.toList()));

        Set<Long> typeIds = new LinkedHashSet<>();
        issueMap.values().forEach(issue -> typeIds.add(issue.getCertificateTypeId()));
        allGrants.values().forEach(grant -> typeIds.add(grant.getCertificateTypeId()));
        typeIds.remove(null);
        Map<Long, CertificateType> typeMap = loadByIds(typeIds, ids -> typeMapper.selectBatchIds(ids),
                CertificateType::getCertificateTypeId);
        Map<Long, CertificateLevel> levelMap = loadLevelMap();
        Map<Long, List<CertificateIssueMember>> issueMembers = loadIssueMembers(issueIds);

        List<Draft> drafts = new ArrayList<>();
        Map<Long, List<CertificateGrant>> modernByIssue = modern.stream()
                .collect(Collectors.groupingBy(CertificateGrant::getIssueId, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<Long, List<CertificateGrant>> entry : modernByIssue.entrySet()) {
            CertificateIssue issue = issueMap.get(entry.getKey());
            if (issue == null || !"active".equals(issue.getStatus())) continue;
            CertificateGrant ownGrant = entry.getValue().stream()
                    .filter(grant -> belongsTo(grant, matchedUser, school, studentId))
                    .findFirst().orElse(null);
            if (ownGrant == null) continue;

            CertificateType type = typeMap.get(issue.getCertificateTypeId());
            CertificateLevel level = type == null ? null : levelMap.get(type.getTypeId());
            List<CertificateIssueMember> members = issueMembers.getOrDefault(issue.getIssueId(), List.of());
            List<RecipientRaw> recipients = members.stream()
                    .map(member -> new RecipientRaw(member.getMemberName(), member.getStudentId(),
                            member.getSchoolName(), member.getUserId()))
                    .toList();
            if (recipients.isEmpty()) {
                recipients = entry.getValue().stream()
                        .map(grant -> new RecipientRaw(grant.getRealName(), grant.getUserAccount(),
                                grant.getSchoolName(), grant.getUserId()))
                        .toList();
            }

            Draft draft = new Draft();
            draft.certificate.setCertificateId("issued:" + issue.getIssueId());
            draft.certificate.setSource("issued");
            draft.certificate.setCertificateNo(issue.getCertificateNo());
            draft.certificate.setContestLevel(firstNonBlank(
                    type == null ? null : type.getLevelScope(),
                    issue.getLevelScope(),
                    level == null ? null : level.getLevelType()));
            draft.certificate.setContestName(type == null ? null : type.getTypeName());
            draft.certificate.setAwardLevel(firstNonBlank(issue.getAwardName(),
                    level == null ? null : level.getRankType(),
                    level == null ? null : level.getName()));
            draft.certificate.setTeamType(Integer.valueOf(1).equals(issue.getCertificateKind()) ? "团队" : "个人");
            draft.certificate.setTeamName(issue.getTeamName());
            draft.certificate.setFileType("PDF");
            draft.certificate.setFileName(issuedFileName(issue.getCertificateNo()));
            draft.rawRecipients.addAll(recipients);
            draft.sortDate = firstNonNull(type == null ? null : type.getTime(), issue.getIssueDate());
            draft.certificate.setAwardDate(formatDate(draft.sortDate));
            if (type != null) {
                draft.tokenType = CertificateExternalTokenService.TYPE_GRANT;
                draft.tokenId = ownGrant.getCertificateDownloadId();
            }
            drafts.add(draft);
        }

        Set<String> processedGroups = new HashSet<>();
        for (CertificateGrant grant : legacy) {
            String groupKey = StringUtils.hasText(grant.getGroupId())
                    ? legacyGroupKey(grant) : "single:" + grant.getCertificateDownloadId();
            if (!processedGroups.add(groupKey)) continue;
            List<CertificateGrant> group = StringUtils.hasText(grant.getGroupId())
                    ? grantsByGroup.getOrDefault(groupKey, List.of(grant))
                    : List.of(grant);
            CertificateGrant ownGrant = group.stream()
                    .filter(item -> belongsTo(item, matchedUser, school, studentId))
                    .findFirst().orElse(null);
            if (ownGrant == null) continue;

            CertificateType type = typeMap.get(ownGrant.getCertificateTypeId());
            CertificateLevel level = type == null ? null : levelMap.get(type.getTypeId());
            List<CertificateGrant> sortedGroup = group.stream()
                    .sorted(Comparator.comparing(CertificateGrant::getCertificateDownloadId,
                            Comparator.nullsLast(Long::compareTo)))
                    .toList();
            Draft draft = new Draft();
            draft.certificate.setCertificateId("grant:" + ownGrant.getCertificateDownloadId());
            draft.certificate.setSource("issued");
            draft.certificate.setContestLevel(firstNonBlank(
                    type == null ? null : type.getLevelScope(),
                    level == null ? null : level.getLevelType()));
            draft.certificate.setContestName(type == null ? null : type.getTypeName());
            draft.certificate.setAwardLevel(level == null ? null : level.getRankType());
            draft.certificate.setTeamType(sortedGroup.size() > 1
                    || (type != null && Integer.valueOf(1).equals(type.getIsTeam())) ? "团队" : "个人");
            draft.certificate.setFileType("PDF");
            draft.certificate.setFileName(issuedFileName(null));
            draft.rawRecipients.addAll(sortedGroup.stream()
                    .map(item -> new RecipientRaw(item.getRealName(), item.getUserAccount(),
                            item.getSchoolName(), item.getUserId()))
                    .toList());
            draft.sortDate = type == null ? null : type.getTime();
            draft.certificate.setAwardDate(formatDate(draft.sortDate));
            if (type != null) {
                draft.tokenType = CertificateExternalTokenService.TYPE_GRANT;
                draft.tokenId = ownGrant.getCertificateDownloadId();
            }
            drafts.add(draft);
        }
        return drafts;
    }

    private boolean belongsTo(CertificateGrant grant, Users matchedUser, String school, String studentId) {
        if (grant == null) return false;
        boolean snapshotMatches = same(grant.getSchoolName(), school)
                && same(grant.getUserAccount(), studentId);
        if (matchedUser == null) return snapshotMatches;
        if (grant.getUserId() != null) {
            // 已绑定用户时与站内“我的证书”使用同一身份规则，避免历史错误绑定越权。
            return grant.getUserId().equals(matchedUser.getUserId())
                    && certificateIdentityService.owns(matchedUser, grant);
        }
        // 未绑定发放记录按证书快照的学校、学号和姓名匹配当前实名用户。
        return snapshotMatches && same(grant.getRealName(), matchedUser.getRealName());
    }

    private String legacyGroupKey(CertificateGrant grant) {
        return "group:" + grant.getGroupId() + ":" + grant.getCertificateTypeId();
    }

    private Map<Long, List<CertificateIssueMember>> loadIssueMembers(Set<Long> issueIds) {
        if (issueIds.isEmpty()) return Map.of();
        return issueMemberMapper.selectList(new QueryWrapper<CertificateIssueMember>()
                        .in("issue_id", issueIds)
                        .orderByAsc("sort_order", "issue_member_id"))
                .stream()
                .collect(Collectors.groupingBy(CertificateIssueMember::getIssueId,
                        LinkedHashMap::new, Collectors.toList()));
    }

    // ---------------------------------------------------------------------
    // 审核通过的自主认证奖项
    // ---------------------------------------------------------------------

    private List<Draft> verifiedDrafts(String school, String studentId, Users matchedUser,
                                       AcademicResolver academics) {
        LinkedHashMap<Long, CertificateVerify> verifies = new LinkedHashMap<>();
        if (matchedUser != null) {
            verifyMapper.selectMyHonorWall(matchedUser.getUserId())
                    .forEach(verify -> verifies.put(verify.getCertificateVerifyId(), verify));
        }

        QueryWrapper<CertificateMember> memberQuery = new QueryWrapper<>();
        memberQuery.and(wrapper -> {
            wrapper.and(identity -> identity.eq("school_name", school).eq("student_id", studentId));
            if (matchedUser != null) wrapper.or().eq("user_id", matchedUser.getUserId());
        });
        List<CertificateMember> matchedMembers = memberMapper.selectList(memberQuery);
        Set<Long> snapshotVerifyIds = new LinkedHashSet<>();
        for (CertificateMember member : matchedMembers) {
            if (matchedUser != null) {
                // 已注册用户只接受与站内“我的证书”相同规则的绑定成员，或姓名与实名一致的未绑定快照。
                if (member.getUserId() != null) {
                    if (!member.getUserId().equals(matchedUser.getUserId())
                            || !certificateIdentityService.ownsMember(matchedUser, member)) continue;
                } else if (!same(member.getName(), matchedUser.getRealName())) {
                    continue;
                }
            }
            snapshotVerifyIds.add(member.getCertificateVerifyId());
        }
        if (!snapshotVerifyIds.isEmpty()) {
            verifyMapper.selectBatchIds(snapshotVerifyIds).stream()
                    .filter(verify -> "approved".equals(verify.getStatus()))
                    .forEach(verify -> verifies.put(verify.getCertificateVerifyId(), verify));
        }
        if (verifies.isEmpty()) return List.of();

        Set<Long> verifyIds = verifies.keySet();
        Map<Long, List<CertificateMember>> membersMap = memberMapper.selectList(
                        new QueryWrapper<CertificateMember>()
                                .in("certificate_verify_id", verifyIds)
                                .orderByAsc("sort_order", "member_id"))
                .stream()
                .collect(Collectors.groupingBy(CertificateMember::getCertificateVerifyId,
                        LinkedHashMap::new, Collectors.toList()));

        Set<Long> applicantIds = verifies.values().stream().map(CertificateVerify::getUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Users> applicants = loadByIds(applicantIds, ids -> userMapper.selectBatchIds(ids),
                Users::getUserId);
        academics.ensure(applicants.values());

        Set<Long> categoryIds = verifies.values().stream().map(CertificateVerify::getCategoryId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, ContestCategory> categories = loadByIds(categoryIds, ids -> categoryMapper.selectBatchIds(ids),
                ContestCategory::getCategoryId);
        Map<Long, CertificateLevel> levels = loadLevelMap();

        Set<Long> fileIds = verifies.values().stream().map(CertificateVerify::getFileId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, FileSystem> files = loadByIds(fileIds, ids -> fileMapper.selectBatchIds(ids),
                FileSystem::getFileId);

        List<Draft> drafts = new ArrayList<>();
        for (CertificateVerify verify : verifies.values()) {
            List<CertificateMember> members = membersMap.getOrDefault(verify.getCertificateVerifyId(), List.of());
            Users applicant = applicants.get(verify.getUserId());
            List<RecipientRaw> recipients = members.isEmpty()
                    ? (applicant == null ? List.of() : List.of(new RecipientRaw(applicant.getRealName(),
                    applicant.getNumberId(), academics.universityName(applicant), applicant.getUserId())))
                    : members.stream().map(member -> new RecipientRaw(member.getName(), member.getStudentId(),
                    member.getSchoolName(), member.getUserId())).toList();

            CertificateLevel level = verify.getLevelId() == null ? null : levels.get(verify.getLevelId());
            ContestCategory category = verify.getCategoryId() == null ? null : categories.get(verify.getCategoryId());
            FileSystem file = verify.getFileId() == null ? null : files.get(verify.getFileId());

            Draft draft = new Draft();
            draft.certificate.setCertificateId("verified:" + verify.getCertificateVerifyId());
            draft.certificate.setSource("verified");
            draft.certificate.setContestLevel(level == null ? null : level.getLevelType());
            draft.certificate.setContestCategory(category == null ? null : category.getName());
            draft.certificate.setContestName(verify.getEventName());
            draft.certificate.setAwardLevel(level == null ? null : level.getRankType());
            draft.certificate.setFirstAdvisor(verify.getAdvisor());
            draft.certificate.setTeamType(Integer.valueOf(1).equals(verify.getIsTeam()) ? "团队" : "个人");
            draft.certificate.setRemark(verify.getSubProjectName());
            draft.certificate.setFileType(fileType(file));
            draft.certificate.setFileName(file == null ? null : file.getName());
            draft.rawRecipients.addAll(recipients);
            draft.sortDate = verify.getTime();
            draft.certificate.setAwardDate(formatDate(draft.sortDate));
            if (file != null) {
                draft.tokenType = CertificateExternalTokenService.TYPE_VERIFY;
                draft.tokenId = verify.getCertificateVerifyId();
                draft.tokenFileId = verify.getFileId();
            }
            drafts.add(draft);
        }
        return drafts;
    }

    // ---------------------------------------------------------------------
    // 收件人学籍补齐与响应组装
    // ---------------------------------------------------------------------

    private void enrichRecipients(List<Draft> drafts, AcademicResolver academics, Users matchedUser) {
        Set<String> studentIds = drafts.stream()
                .flatMap(draft -> draft.rawRecipients.stream())
                .map(RecipientRaw::studentId)
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> recipientUserIds = drafts.stream()
                .flatMap(draft -> draft.rawRecipients.stream())
                .map(RecipientRaw::userId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        LinkedHashMap<Long, Users> uniqueUsers = new LinkedHashMap<>();
        for (Users user : loadUsersByNumberIds(studentIds)) {
            if (user.getUserId() != null) uniqueUsers.putIfAbsent(user.getUserId(), user);
        }
        if (!recipientUserIds.isEmpty()) {
            List<Users> linkedUsers = userMapper.selectBatchIds(recipientUserIds);
            if (linkedUsers != null) {
                for (Users user : linkedUsers) {
                    if (user.getUserId() != null) uniqueUsers.putIfAbsent(user.getUserId(), user);
                }
            }
        }
        if (matchedUser != null) uniqueUsers.putIfAbsent(matchedUser.getUserId(), matchedUser);
        List<Users> users = new ArrayList<>(uniqueUsers.values());
        academics.ensure(users);

        Map<Long, Users> byUserId = uniqueUsers;
        Map<String, Users> bySchoolAndNumber = new HashMap<>();
        Map<String, List<Users>> byNumber = new HashMap<>();
        for (Users user : users) {
            if (!StringUtils.hasText(user.getNumberId())) continue;
            byNumber.computeIfAbsent(user.getNumberId().trim(), ignored -> new ArrayList<>()).add(user);
            Academic academic = academics.academic(user);
            if (academic != null && StringUtils.hasText(academic.universityName())) {
                bySchoolAndNumber.putIfAbsent(schoolNumberKey(academic.universityName(), user.getNumberId()), user);
            }
        }

        for (Draft draft : drafts) {
            List<ExternalCertificateVO.Recipient> recipients = new ArrayList<>(draft.rawRecipients.size());
            for (RecipientRaw raw : draft.rawRecipients) {
                Users user = raw.userId() == null ? null : byUserId.get(raw.userId());
                if (!recipientUserMatches(user, raw, academics)) user = null;
                if (user == null && StringUtils.hasText(raw.schoolName()) && StringUtils.hasText(raw.studentId())) {
                    user = bySchoolAndNumber.get(schoolNumberKey(raw.schoolName(), raw.studentId()));
                    if (!recipientUserMatches(user, raw, academics)) user = null;
                }
                if (user == null && StringUtils.hasText(raw.studentId())) {
                    List<Users> candidates = byNumber.getOrDefault(raw.studentId().trim(), List.of());
                    if (candidates.size() == 1 && recipientUserMatches(candidates.get(0), raw, academics)) {
                        user = candidates.get(0);
                    }
                }
                Academic academic = academics.academic(user);
                ExternalCertificateVO.Recipient recipient = new ExternalCertificateVO.Recipient();
                recipient.setName(raw.name());
                recipient.setStudentId(raw.studentId());
                recipient.setUniversityName(academic != null && StringUtils.hasText(academic.universityName())
                        ? academic.universityName() : raw.schoolName());
                if (academic != null) {
                    recipient.setCollegeName(academic.collegeName());
                    recipient.setMajorName(academic.majorName());
                    recipient.setClassName(academic.className());
                }
                recipients.add(recipient);
            }
            draft.certificate.setRecipients(recipients);
        }
    }

    /** 只有学号、姓名（快照中有值时）和学校都匹配时才用该用户补齐学籍，避免历史错绑串人。 */
    private boolean recipientUserMatches(Users user, RecipientRaw raw, AcademicResolver academics) {
        if (user == null) return false;
        if (StringUtils.hasText(raw.studentId()) && !same(user.getNumberId(), raw.studentId())) return false;
        if (StringUtils.hasText(raw.name()) && !same(user.getRealName(), raw.name())) return false;
        if (!StringUtils.hasText(raw.schoolName())) return true;
        Academic academic = academics.academic(user);
        return academic == null || !StringUtils.hasText(academic.universityName())
                || same(academic.universityName(), raw.schoolName());
    }

    private void applyRecipients(Draft draft) {
        draft.certificate.setStudentNames(draft.certificate.getRecipients().stream()
                .map(ExternalCertificateVO.Recipient::getName)
                .filter(StringUtils::hasText)
                .collect(Collectors.joining("、")));
        draft.certificate.setStudentIds(draft.certificate.getRecipients().stream()
                .map(ExternalCertificateVO.Recipient::getStudentId)
                .filter(StringUtils::hasText)
                .collect(Collectors.joining("、")));
    }

    private void applyAcademic(ExternalCertificateVO certificate, Academic academic, String school) {
        if (academic == null) {
            certificate.setUniversityName(school);
            return;
        }
        certificate.setUniversityName(StringUtils.hasText(academic.universityName())
                ? academic.universityName() : school);
        certificate.setCollegeName(academic.collegeName());
        certificate.setMajorName(academic.majorName());
        certificate.setClassName(academic.className());
    }

    private void applyFileLinks(Draft draft, String apiBase) {
        if (!StringUtils.hasText(apiBase) || !StringUtils.hasText(draft.tokenType) || draft.tokenId == null) {
            return;
        }
        String token = CertificateExternalTokenService.TYPE_VERIFY.equals(draft.tokenType)
                ? tokenService.issueVerify(draft.tokenId, draft.tokenFileId)
                : tokenService.issueGrant(draft.tokenId);
        draft.certificate.setPreviewUrl(apiBase + "/external/certificate/file/" + token + "/preview");
        draft.certificate.setDownloadUrl(apiBase + "/external/certificate/file/" + token + "/download");
    }

    private ExternalCertificateListVO.Student toStudent(Users user, Academic academic, String school) {
        if (user == null) return null;
        ExternalCertificateListVO.Student student = new ExternalCertificateListVO.Student();
        student.setRealName(user.getRealName());
        student.setStudentId(user.getNumberId());
        student.setUniversityName(academic != null && StringUtils.hasText(academic.universityName())
                ? academic.universityName() : school);
        if (academic != null) {
            student.setCollegeName(academic.collegeName());
            student.setMajorName(academic.majorName());
            student.setClassName(academic.className());
        }
        return student;
    }

    private int compareDrafts(Draft first, Draft second) {
        if (first.sortDate != null && second.sortDate != null) {
            int compared = second.sortDate.compareTo(first.sortDate);
            if (compared != 0) return compared;
        } else if (first.sortDate != null) {
            return -1;
        } else if (second.sortDate != null) {
            return 1;
        }
        return first.certificate.getCertificateId().compareTo(second.certificate.getCertificateId());
    }

    private List<Users> loadUsersByNumberIds(Set<String> studentIds) {
        if (studentIds.isEmpty()) return List.of();
        List<String> values = new ArrayList<>(studentIds);
        List<Users> users = new ArrayList<>();
        for (int start = 0; start < values.size(); start += USER_LOOKUP_CHUNK) {
            int end = Math.min(start + USER_LOOKUP_CHUNK, values.size());
            users.addAll(userMapper.selectList(new QueryWrapper<Users>()
                    .in("number_id", values.subList(start, end))
                    .eq("account_status", "normal")
                    .orderByAsc("user_id")));
        }
        return users;
    }

    private Map<Long, CertificateLevel> loadLevelMap() {
        return levelMapper.selectList(new QueryWrapper<CertificateLevel>()
                        .select("level_id", "name", "level_type", "rank_type"))
                .stream()
                .collect(Collectors.toMap(CertificateLevel::getLevelId, level -> level,
                        (first, ignored) -> first, LinkedHashMap::new));
    }

    private <T> Map<Long, T> loadByIds(Collection<Long> ids,
                                       java.util.function.Function<Collection<Long>, List<T>> loader,
                                       java.util.function.Function<T, Long> idGetter) {
        if (ids == null || ids.isEmpty()) return Map.of();
        List<T> values = loader.apply(ids);
        if (values == null || values.isEmpty()) return Map.of();
        Map<Long, T> result = new LinkedHashMap<>();
        for (T value : values) {
            Long id = idGetter.apply(value);
            if (id != null) result.put(id, value);
        }
        return result;
    }

    private static String issuedFileName(String certificateNo) {
        return StringUtils.hasText(certificateNo) ? "certificate-" + certificateNo.trim() + ".pdf" : "certificate.pdf";
    }

    private static String fileType(FileSystem file) {
        if (file == null) return null;
        String type = file.getType();
        if (!StringUtils.hasText(type)) return "IMAGE";
        return (type.startsWith(".") ? type.substring(1) : type).toUpperCase(Locale.ROOT);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String value : values) if (StringUtils.hasText(value)) return value.trim();
        return null;
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    private static String schoolNumberKey(String school, String studentId) {
        return (school == null ? "" : school.trim()) + "\u0001"
                + (studentId == null ? "" : studentId.trim());
    }

    private static String normalize(String value) {
        return value == null ? null : value.replace('\u3000', ' ').trim();
    }

    private static String stripTrailingSlash(String value) {
        if (!StringUtils.hasText(value)) return "";
        return value.trim().replaceAll("/+$", "");
    }

    private static String formatDate(LocalDate date) {
        return date == null ? null : date.format(DATE_FORMAT);
    }

    /** 批量加载学校/学院/专业，避免逐条证书查询。 */
    private final class AcademicResolver {
        private final Map<Long, Major> majors = new HashMap<>();
        private final Map<Long, School> schools = new HashMap<>();
        private final Map<Long, University> universities = new HashMap<>();
        private final Set<Long> loadedMajorIds = new HashSet<>();
        private final Set<Long> loadedSchoolIds = new HashSet<>();
        private final Set<Long> loadedUniversityIds = new HashSet<>();

        private void ensure(Collection<Users> users) {
            if (users == null || users.isEmpty()) return;
            Set<Long> majorIds = users.stream().map(Users::getMajorId)
                    .filter(id -> id != null && !loadedMajorIds.contains(id))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (majorIds.isEmpty()) return;
            List<Major> loadedMajors = majorMapper.selectBatchIds(majorIds);
            loadedMajorIds.addAll(majorIds);
            if (loadedMajors == null) return;
            for (Major major : loadedMajors) if (major.getMajorId() != null) majors.put(major.getMajorId(), major);

            Set<Long> schoolIds = loadedMajors.stream().map(Major::getSchoolId)
                    .filter(id -> id != null && !loadedSchoolIds.contains(id))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (!schoolIds.isEmpty()) {
                List<School> loadedSchools = schoolMapper.selectBatchIds(schoolIds);
                loadedSchoolIds.addAll(schoolIds);
                if (loadedSchools != null) {
                    for (School school : loadedSchools) if (school.getSchoolId() != null) schools.put(school.getSchoolId(), school);
                }
            }

            Set<Long> universityIds = loadedMajors.stream().map(Major::getSchoolId)
                    .map(schools::get).filter(Objects::nonNull).map(School::getUniversityId)
                    .filter(id -> id != null && !loadedUniversityIds.contains(id))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (!universityIds.isEmpty()) {
                List<University> loadedUniversities = universityMapper.selectBatchIds(universityIds);
                loadedUniversityIds.addAll(universityIds);
                if (loadedUniversities != null) {
                    for (University university : loadedUniversities) {
                        if (university.getUniversityId() != null) universities.put(university.getUniversityId(), university);
                    }
                }
            }
        }

        private Academic academic(Users user) {
            if (user == null) return null;
            Major major = user.getMajorId() == null ? null : majors.get(user.getMajorId());
            School school = major == null || major.getSchoolId() == null ? null : schools.get(major.getSchoolId());
            University university = school == null || school.getUniversityId() == null
                    ? null : universities.get(school.getUniversityId());
            return new Academic(
                    university == null ? null : university.getUniversityName(),
                    school == null ? null : school.getSchoolName(),
                    major == null ? null : major.getMajorName(),
                    user.getClassName());
        }

        private String universityName(Users user) {
            Academic academic = academic(user);
            return academic == null ? null : academic.universityName();
        }
    }
}
