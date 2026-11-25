package com.cwnupaa.backend.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.cwnupaa.backend.dto.IdentityReviewClaim;
import com.cwnupaa.backend.entity.AuditRecords;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.AuditRecordsMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Service
public class IdentityReviewDecisionService {
    private static final Logger log = LoggerFactory.getLogger(IdentityReviewDecisionService.class);

    private final UserMapper users;
    private final AuditRecordsMapper audits;
    private final CertificateGrantService certificates;
    private final AccountSecurityService sessions;
    private final SecurityAuditService securityAudit;
    private final AuthStateChangeService authState;
    private final NotificationService notifications;
    private final EmailService email;

    public IdentityReviewDecisionService(UserMapper users, AuditRecordsMapper audits,
                                         CertificateGrantService certificates, AccountSecurityService sessions,
                                         SecurityAuditService securityAudit, AuthStateChangeService authState,
                                         NotificationService notifications, EmailService email) {
        this.users = users;
        this.audits = audits;
        this.certificates = certificates;
        this.sessions = sessions;
        this.securityAudit = securityAudit;
        this.authState = authState;
        this.notifications = notifications;
        this.email = email;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean completeAutomatic(IdentityReviewClaim claim, boolean pass, String reason, Long initiatedBy) {
        Users user = users.selectOne(new QueryWrapper<Users>().eq("user_id", claim.userId()).last("FOR UPDATE"));
        if (user == null || !"pending".equals(user.getAccountStatus()) || !"student".equals(user.getRole())
                || !Objects.equals(user.getStudentCardFileId(), claim.fileId())
                || !Objects.equals(user.getRealName(), claim.realName())
                || !Objects.equals(user.getNumberId(), claim.numberId())
                || !StringUtils.hasText(claim.token())
                || !claim.token().equals(users.selectIdentityReviewToken(claim.userId()))) {
            return false;
        }
        recordDecision(user, null, pass, reason, null);
        if (initiatedBy != null) {
            securityAudit.record(initiatedBy, claim.userId(), "admin-identity-ai-audit", List.of("accountStatus"));
        }
        return true;
    }

    /** The caller holds the applicant row lock and has checked authorization. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordDecision(Users lockedUser, Long operatorId, boolean pass, String reason,
                               HttpServletRequest request) {
        Long userId = lockedUser.getUserId();
        String accountStatus = pass ? "normal" : "restricted";
        if (users.update(null, new UpdateWrapper<Users>().eq("user_id", userId)
                .eq("account_status", "pending").set("account_status", accountStatus)
                .set("identity_review_token", null).set("identity_review_available_at", null)
                .set("identity_review_attempts", 0)) != 1) {
            throw new IllegalStateException("实名认证状态更新失败");
        }
        lockedUser.setAccountStatus(accountStatus);

        AuditRecords record = new AuditRecords();
        record.setBizType("user_auth");
        record.setFileId(lockedUser.getStudentCardFileId());
        record.setUserId(operatorId);
        record.setApplicantId(userId);
        record.setComments(reason);
        record.setStatus(pass ? "approved" : "rejected");
        record.setCreateTime(LocalDateTime.now());
        if (audits.insert(record) != 1) throw new IllegalStateException("实名认证审核记录保存失败");

        if (pass) certificates.linkCertificatesToUser(userId, lockedUser.getNumberId(), null);
        if (operatorId != null) {
            sessions.revokeSessions(lockedUser, request, false);
            securityAudit.record(operatorId, userId, "admin-identity-audit", List.of("accountStatus"));
        }
        authState.notifyChanged(userId);

        String address = lockedUser.getEmail();
        String name = lockedUser.getRealName();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                String title = "【程序设计算法协会】身份认证审核结果通知 - " + (pass ? "认证通过" : "认证未通过");
                String content = pass ? "您的身份认证已通过审核。" : "您的身份认证未通过，原因：" + reason;
                try {
                    notifications.send(userId, 0, title, content);
                    if (StringUtils.hasText(address)) email.sendAuthAuditResultEmail(address, name, pass, reason);
                } catch (RuntimeException e) {
                    log.warn("身份认证通知派发失败：userId={} failureType={}", userId, e.getClass().getSimpleName());
                }
            }
        });
    }
}
