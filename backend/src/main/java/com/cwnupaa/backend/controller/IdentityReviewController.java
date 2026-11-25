package com.cwnupaa.backend.controller;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.AuditRecords;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AuditRecordsMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.AccountSecurityService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/user")
public class IdentityReviewController {
    private final AccountSecurityService sessions;
    private final UserMapper users;
    private final AuditRecordsMapper audits;

    public IdentityReviewController(AccountSecurityService sessions, UserMapper users, AuditRecordsMapper audits) {
        this.sessions = sessions;
        this.users = users;
        this.audits = audits;
    }

    public record ReviewStatus(String status, String reason) {}

    @GetMapping("/auth-review")
    public ResponseEntity<Result<ReviewStatus>> getReview(HttpServletRequest request) {
        Users user = sessions.validateSession(request);
        if (user == null) {
            return ResponseEntity.status(401).cacheControl(CacheControl.noStore())
                    .body(Result.error(401, "未登录或会话已失效"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(reviewStatus(user)));
    }

    private ReviewStatus reviewStatus(Users user) {
        if ("normal".equals(user.getAccountStatus())) return new ReviewStatus("approved", null);
        if (user.getStudentCardFileId() == null) return null;
        if ("pending".equals(user.getAccountStatus())) return new ReviewStatus("pending", null);
        if (!"restricted".equals(user.getAccountStatus())) return null;

        LocalDateTime submittedAt = users.selectIdentitySubmittedAt(user.getUserId());
        AuditRecords record = audits.selectOne(new QueryWrapper<AuditRecords>()
                .eq("applicant_id", user.getUserId()).eq("biz_type", "user_auth")
                .eq("file_id", user.getStudentCardFileId())
                .ge(submittedAt != null, "create_time", submittedAt)
                .orderByDesc("create_time", "audit_id").last("LIMIT 1"));
        return record != null && "rejected".equals(record.getStatus())
                ? new ReviewStatus("rejected", record.getComments()) : null;
    }
}
