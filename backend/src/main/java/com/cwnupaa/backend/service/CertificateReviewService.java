package com.cwnupaa.backend.service;

import com.cwnupaa.backend.common.Result;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class CertificateReviewService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CertificateDuplicateCheck duplicates;
    private final CertificateEvidenceReviewer reviewer;
    private final FileSystemMapper files;
    private final UserMapper users;
    private final EmailService email;
    private final SystemConfigService config;
    public CertificateReviewService(JdbcTemplate jdbc, TransactionTemplate transactions, CertificateDuplicateCheck duplicates,
            CertificateEvidenceReviewer reviewer, FileSystemMapper files, UserMapper users, EmailService email, SystemConfigService config) {
        this.jdbc=jdbc; this.transactions=transactions; this.duplicates=duplicates; this.reviewer=reviewer;
        this.files=files; this.users=users; this.email=email; this.config=config;
    }

    private record Application(long id, long userId, String status, String event, String token) {}
    private record Evidence(Long fileId, long userId, CertificateEvidenceReviewer.Claim claim) {}
    private static final String DUPLICATE = "该获奖记录已在本人或团队成员名下认证或发放，请勿重复认证。";
    private static final String POSSIBLE = "疑似重复认证，请核对已有证书的赛事、届次、赛道、获奖人及落款日期。";

    /** Called after all application and member changes and before submission commits. */
    public void queue(long id) {
        jdbc.update("""
            UPDATE certificate_verify SET ai_review_status='queued',ai_review_reason=NULL,ai_review_started=NULL,
                ai_review_token=NULL,ai_image_hash=NULL,ai_printed_event=NULL,audit_user_id=NULL,replay_time=NULL
            WHERE certificate_verify_id=?
            """,id);
    }

    public boolean reviewNext() {
        if (!config.getIdentityReviewConfig().certificatesEnabled()) return false;
        String token = UUID.randomUUID().toString();
        List<Long> ids = jdbc.queryForList("""
            WITH next AS (SELECT certificate_verify_id FROM certificate_verify WHERE status='pending' AND
                (ai_review_status IS NULL OR ai_review_status='queued' OR (ai_review_status='processing'
                 AND ai_review_started < now()-interval '10 minutes'))
                ORDER BY certificate_verify_id LIMIT 1 FOR UPDATE SKIP LOCKED)
            UPDATE certificate_verify v SET ai_review_status='processing',ai_review_started=now(),ai_review_token=?::uuid
            FROM next WHERE v.certificate_verify_id=next.certificate_verify_id RETURNING v.certificate_verify_id
            """,Long.class,token);
        if (ids.isEmpty()) return false;
        long id = ids.getFirst();
        CertificateEvidenceReviewer.Review review;
        try {
            Evidence evidence = evidence(id);
            FileSystem file = evidence.fileId()==null ? null : files.selectById(evidence.fileId());
            if (file == null || !Objects.equals(file.getUploaderId(), evidence.userId())
                    || (file.getAccessPurpose()!=null && !List.of("CERTIFICATE","GENERAL","").contains(file.getAccessPurpose()))) {
                review = manual("无法核实证书照片的归属或用途，请管理员检查原件。");
            } else {
                review = reviewer.review(evidence.claim(),file);
            }
        } catch (RuntimeException failure) {
            review = manual("证书材料读取或识别服务异常，请管理员核验。");
        }
        var result = review;
        transactions.executeWithoutResult(tx -> finishAutomatic(id,token,result));
        return true;
    }

    private Evidence evidence(long id) {
        return jdbc.queryForObject("""
            SELECT v.file_id,v.user_id,c.name,v.event_name,v.sub_project_name,l.level_type,l.rank_type,v.time::date,
                t.start_time::date,t.end_time::date,v.advisor,coalesce(v.is_team,0)=1,
                ARRAY(SELECT m.name FROM certificate_member m WHERE m.certificate_verify_id=v.certificate_verify_id ORDER BY sort_order,member_id),
                u.real_name
            FROM certificate_verify v LEFT JOIN contest_category c ON c.category_id=v.category_id
            LEFT JOIN certificate_level l ON l.level_id=v.level_id LEFT JOIN term t ON t.term_id=v.term
            LEFT JOIN users u ON u.user_id=v.user_id WHERE v.certificate_verify_id=?
            """,(r,n)->{
                String[] roster=(String[])r.getArray(13).getArray();
                List<String> names=Arrays.asList(roster);
                if (names.isEmpty() && !r.getBoolean(12) && r.getString(14)!=null) names=List.of(r.getString(14));
                return new Evidence(r.getObject(1,Long.class),r.getLong(2),new CertificateEvidenceReviewer.Claim(
                        r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getObject(8,LocalDate.class),
                        r.getObject(9,LocalDate.class),r.getObject(10,LocalDate.class),r.getString(11),r.getBoolean(12),names));
            },id);
    }

    private static CertificateEvidenceReviewer.Review manual(String reason) {
        return new CertificateEvidenceReviewer.Review(CertificateEvidenceReviewer.Outcome.MANUAL,reason);
    }

    private Application lock(long id) {
        // Only final decisions hold this transaction lock. No image reads, AI or mail under it.
        jdbc.query("SELECT pg_advisory_xact_lock(617203,1)",r->{});
        return jdbc.query("""
            SELECT certificate_verify_id,user_id,status,event_name,ai_review_token::text FROM certificate_verify
            WHERE certificate_verify_id=? FOR UPDATE
            """,(r,n)->new Application(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4),r.getString(5)),id)
                .stream().findFirst().orElse(null);
    }

    private void finishAutomatic(long id, String token, CertificateEvidenceReviewer.Review review) {
        Application row=lock(id);
        if (row==null || !"pending".equals(row.status()) || !token.equals(row.token())) return;
        if (!config.getIdentityReviewConfig().certificatesEnabled()) {
            queue(id);
            return;
        }
        String printed=review.printedEventName();
        String hash=review.imageHash();
        jdbc.update("UPDATE certificate_verify SET ai_image_hash=?,ai_printed_event=left(?,500) WHERE certificate_verify_id=?",
                hash!=null && hash.matches("[a-f0-9]{64}") ? hash : null,printed,id);
        var duplicate=duplicates.check(id);
        var outcome=review.outcome();
        String reason=review.reason();
        if (duplicate.match()==CertificateDuplicateCheck.Match.SAME) {
            outcome=CertificateEvidenceReviewer.Outcome.MISMATCH;
            reason=DUPLICATE+" 匹配到"+duplicate.details();
        } else if (outcome==CertificateEvidenceReviewer.Outcome.MATCH && duplicate.match()==CertificateDuplicateCheck.Match.POSSIBLE) {
            outcome=CertificateEvidenceReviewer.Outcome.MANUAL;
            reason=POSSIBLE+" 匹配到"+duplicate.details();
        }
        if (outcome==CertificateEvidenceReviewer.Outcome.MANUAL) {
            jdbc.update("UPDATE certificate_verify SET ai_review_status='manual',ai_review_reason=?,ai_review_token=NULL WHERE certificate_verify_id=?",reason,id);
        } else decide(row,outcome==CertificateEvidenceReviewer.Outcome.MATCH,reason,null);
    }

    public Result<String> manualDecision(long id, boolean pass, String reason, long operator, boolean confirmDistinct, boolean revokeApproved) {
        return transactions.execute(tx -> {
            Application row=lock(id);
            if (row==null) return Result.error("记录不存在");
            String expected = revokeApproved && !pass ? "approved" : "pending";
            if (!expected.equals(row.status())) return Result.error(409,"此申请的审核状态已变更，请刷新列表。");
            if (pass) {
                var match=duplicates.check(id);
                if (match.match()==CertificateDuplicateCheck.Match.SAME) return Result.error(409,DUPLICATE+" 匹配到"+match.details());
                if (match.match()==CertificateDuplicateCheck.Match.POSSIBLE && !confirmDistinct) return Result.error(409,POSSIBLE+" 匹配到"+match.details());
            }
            decide(row,pass,reason,operator);
            return Result.success("审核完成");
        });
    }

    private void decide(Application row, boolean pass, String reason, Long operator) {
        String status=pass?"approved":"rejected";
        jdbc.update("""
            UPDATE certificate_verify SET status=?,comments=?,audit_user_id=?,replay_time=localtimestamp,
            ai_review_token=NULL, ai_review_status=CASE WHEN ?::bigint IS NULL THEN ? WHEN ai_review_status='manual' THEN 'manual' ELSE NULL END,
            ai_review_reason=CASE WHEN ?::bigint IS NULL THEN ? ELSE ai_review_reason END WHERE certificate_verify_id=?
            """,status,reason,operator,operator,status,operator,reason,row.id());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCommit() {
                var user=users.selectById(row.userId());
                if(user!=null && user.getEmail()!=null && !user.getEmail().isBlank())
                    email.sendCertificateAuditResultEmail(user.getEmail(),user.getRealName(),row.event(),pass,reason);
            }
        });
    }
}
