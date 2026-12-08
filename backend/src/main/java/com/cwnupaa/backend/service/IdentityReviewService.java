package com.cwnupaa.backend.service;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.dto.IdentityReviewClaim;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.IdentityReviewClient.ExtractedIdentity;
import com.cwnupaa.backend.utils.SecurityUtils;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.text.Normalizer;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class IdentityReviewService {
    static final String MISSING_IDENTITY = "请上传学生证或者朝阳卡等包含学号姓名的证明，若无学生证朝阳卡可上传教务系统截图";
    static final String MISMATCH = "图片中的姓名或学号与填写的信息不一致，请核对填写的信息或重新上传证明";
    static final String APPROVED = "图片中的姓名和学号与填写的信息一致";
    private static final int MAX_ATTEMPTS = 1 + 5;
    private static final int RETRY_DELAY_MINUTES = 2;
    private static final String STALE_APPLICATION = "原申请已处理或材料已变更，请刷新审核队列";
    private static final Logger log = LoggerFactory.getLogger(IdentityReviewService.class);
    private static final String CLAIM_SQL = """
            UPDATE users SET identity_review_token = ?,
                             identity_review_available_at = LOCALTIMESTAMP + INTERVAL '5 minutes',
                             identity_review_attempts = LEAST(identity_review_attempts + 1, ?)
            WHERE user_id = (%s)
            RETURNING user_id, student_card_file_id, real_name, number_id, identity_review_token
            """;
    private static final String CLAIM_NEXT = CLAIM_SQL.formatted("""
            SELECT user_id FROM users
            WHERE account_status = 'pending' AND role = 'student'
              AND identity_review_available_at <= LOCALTIMESTAMP
              AND identity_review_attempts < ?
            ORDER BY identity_review_available_at, user_id
            LIMIT 1 FOR UPDATE SKIP LOCKED
            """);
    private static final String CLAIM_REQUESTED = CLAIM_SQL.formatted("""
            SELECT user_id FROM users
            WHERE user_id = ? AND student_card_file_id = ?
              AND account_status = 'pending' AND role = 'student'
              AND (identity_review_token IS NULL OR identity_review_available_at <= LOCALTIMESTAMP)
            FOR UPDATE
            """);
    private static final RowMapper<IdentityReviewClaim> REVIEW_CLAIM = (rs, row) ->
            new IdentityReviewClaim(rs.getObject("user_id", Long.class),
                    rs.getObject("student_card_file_id", Long.class), rs.getString("real_name"),
                    rs.getString("number_id"), rs.getString("identity_review_token"));

    private final JdbcTemplate jdbc;
    private final UserMapper users;
    private final FileSystemMapper files;
    private final IdentityReviewClient client;
    private final IdentityReviewDecisionService decisions;

    public IdentityReviewService(JdbcTemplate jdbc, UserMapper users, FileSystemMapper files,
                                 IdentityReviewClient client, IdentityReviewDecisionService decisions) {
        this.jdbc = jdbc;
        this.users = users;
        this.files = files;
        this.client = client;
        this.decisions = decisions;
    }

    public record Outcome(String status, String reason) {}

    public Result<Outcome> reviewNow(Long userId, Long fileId, UserProfileVO operator) {
        if (!SecurityUtils.hasPermission(operator, "manage_user_status")
                || !SecurityUtils.hasPermission(operator, "manage_user")) {
            return Result.error(403, "无权限审核该账号");
        }
        if (userId == null || userId <= 0 || fileId == null || fileId <= 0) {
            return Result.error(400, "申请或证明图片无效");
        }
        Users target = users.selectById(userId);
        if (target == null) return Result.error(404, "用户不存在");
        if (!SecurityUtils.canManageTarget(operator, target)) return Result.error(403, "无权限审核该账号");
        if (!"student".equals(target.getRole())) {
            return Result.error(403, "该身份类型需要人工审核");
        }
        if (!isPendingStudentMaterial(target, fileId)) return Result.error(409, STALE_APPLICATION);
        if (!client.isEnabled()) return Result.error(503, "请先在系统配置中启用实名认证 AI 审核并填写 API 配置");

        List<IdentityReviewClaim> claims = jdbc.query(CLAIM_REQUESTED, REVIEW_CLAIM,
                UUID.randomUUID().toString(), MAX_ATTEMPTS, userId, fileId);
        if (claims.isEmpty()) {
            return isPendingStudentMaterial(users.selectById(userId), fileId)
                    ? Result.error(423, "该申请正在进行 AI 审核，请稍后刷新审核队列")
                    : Result.error(409, STALE_APPLICATION);
        }
        return reviewClaim(claims.getFirst(), operator.getUserId());
    }

    public boolean reviewNext() {
        if (!client.isEnabled()) return false;
        List<IdentityReviewClaim> claims = jdbc.query(CLAIM_NEXT, REVIEW_CLAIM,
                UUID.randomUUID().toString(), MAX_ATTEMPTS, MAX_ATTEMPTS);
        if (claims.isEmpty()) return false;
        reviewClaim(claims.getFirst(), null);
        return true;
    }

    private static boolean isPendingStudentMaterial(Users user, Long fileId) {
        return user != null && "pending".equals(user.getAccountStatus()) && "student".equals(user.getRole())
                && Objects.equals(user.getStudentCardFileId(), fileId);
    }

    private Result<Outcome> reviewClaim(IdentityReviewClaim claim, Long initiatedBy) {
        // Both entry points claim in one DB statement. The external call runs outside the decision transaction.
        FileSystem file = claim.fileId() == null ? null : files.selectById(claim.fileId());
        ExtractedIdentity extracted;
        try {
            extracted = client.extract(file);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.error(503, "AI 审核已中断，请稍后刷新审核队列");
        } catch (Exception e) {
            log.warn("实名认证图片识别失败，用户 ID {} ({})", claim.userId(), e.getClass().getSimpleName());
            return retryAfterFailure(claim);
        }

        String reason = decisionReason(claim, extracted);
        boolean pass = APPROVED.equals(reason);
        if (!decisions.completeAutomatic(claim, pass, reason, initiatedBy)) {
            releaseClaim(claim);
            return Result.error(409, STALE_APPLICATION);
        }
        return Result.success(new Outcome(pass ? "approved" : "rejected", reason));
    }

    private Result<Outcome> retryAfterFailure(IdentityReviewClaim claim) {
        List<Boolean> scheduled = jdbc.queryForList("""
                UPDATE users SET identity_review_token = NULL,
                    identity_review_available_at = CASE WHEN identity_review_attempts < ?
                        THEN LOCALTIMESTAMP + (? * INTERVAL '1 minute') ELSE NULL END
                WHERE user_id = ? AND identity_review_token = ? AND account_status = 'pending' AND role = 'student'
                RETURNING identity_review_available_at IS NOT NULL
                """, Boolean.class, MAX_ATTEMPTS, RETRY_DELAY_MINUTES, claim.userId(), claim.token());
        if (scheduled.isEmpty()) return Result.error(409, STALE_APPLICATION);
        return Result.error(503, scheduled.getFirst()
                ? "AI 未能读取材料，%d 分钟后会自动重试，也可继续人工审核".formatted(RETRY_DELAY_MINUTES)
                : "AI 自动重试次数已用完，请继续人工审核");
    }

    private void releaseClaim(IdentityReviewClaim claim) {
        jdbc.update("UPDATE users SET identity_review_token = NULL, identity_review_available_at = NULL " +
                "WHERE user_id = ? AND identity_review_token = ?", claim.userId(), claim.token());
    }

    static String decisionReason(IdentityReviewClaim claim, ExtractedIdentity extracted) {
        if (!StringUtils.hasText(extracted.realName()) || !StringUtils.hasText(extracted.studentNumber())) {
            return MISSING_IDENTITY;
        }
        if (!normalizeName(extracted.realName()).equals(normalizeName(claim.realName()))
                || !normalizeNumber(extracted.studentNumber()).equals(normalizeNumber(claim.numberId()))) {
            return MISMATCH;
        }
        return APPROVED;
    }

    private static String normalizeName(String value) {
        return value == null ? "" : Normalizer.normalize(value.strip(), Normalizer.Form.NFC);
    }

    private static String normalizeNumber(String value) {
        if (value == null) return "";
        StringBuilder result = new StringBuilder();
        value.strip().codePoints().forEach(character -> {
            boolean fullWidthLetterOrDigit = character >= '０' && character <= '９'
                    || character >= 'Ａ' && character <= 'Ｚ' || character >= 'ａ' && character <= 'ｚ';
            result.appendCodePoint(fullWidthLetterOrDigit ? character - 0xFEE0 : character);
        });
        return result.toString();
    }
}
