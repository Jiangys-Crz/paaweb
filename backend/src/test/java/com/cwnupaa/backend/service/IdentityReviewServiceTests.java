package com.cwnupaa.backend.service;

import com.cwnupaa.backend.dto.IdentityReviewClaim;
import com.cwnupaa.backend.entity.FileSystem;
import com.cwnupaa.backend.entity.Users;
import com.cwnupaa.backend.mapper.FileSystemMapper;
import com.cwnupaa.backend.mapper.UserMapper;
import com.cwnupaa.backend.service.IdentityReviewClient.ExtractedIdentity;
import com.cwnupaa.backend.vo.UserProfileVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IdentityReviewServiceTests {
    private static final IdentityReviewClaim CLAIM = new IdentityReviewClaim(1L, 2L, "李晓明", "001234", "claim");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UserMapper users = mock(UserMapper.class);
    private final FileSystemMapper files = mock(FileSystemMapper.class);
    private final IdentityReviewClient client = mock(IdentityReviewClient.class);
    private final IdentityReviewDecisionService decisions = mock(IdentityReviewDecisionService.class);
    private final IdentityReviewService reviews = new IdentityReviewService(jdbc, users, files, client, decisions);
    private final FileSystem file = new FileSystem();

    @Test
    void requiresBothFieldsAndReturnsTheRequestedGuidance() {
        for (var identity : new ExtractedIdentity[] { new ExtractedIdentity(null, "001234"),
                new ExtractedIdentity("李晓明", null), new ExtractedIdentity(null, null) }) {
            assertThat(IdentityReviewService.decisionReason(CLAIM, identity)).isEqualTo(
                    "请上传学生证或者朝阳卡等包含学号姓名的证明，若无学生证朝阳卡可上传教务系统截图");
        }
    }

    @Test
    void comparesBothFieldsPreservingLeadingZeroes() {
        assertThat(IdentityReviewService.decisionReason(CLAIM, new ExtractedIdentity(" 李晓明 ", "００１２３４")))
                .isEqualTo(IdentityReviewService.APPROVED);
        assertThat(IdentityReviewService.decisionReason(CLAIM, new ExtractedIdentity("李晓明", "1234")))
                .isEqualTo(IdentityReviewService.MISMATCH);
        assertThat(IdentityReviewService.decisionReason(CLAIM, new ExtractedIdentity("李小明", "001234")))
                .isEqualTo(IdentityReviewService.MISMATCH);
    }

    @Test
    void automaticProviderFailureSchedulesTheNextAttempt() throws Exception {
        when(client.isEnabled()).thenReturn(true);
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<IdentityReviewClaim>>any(), anyString(), eq(6), eq(6)))
                .thenReturn(List.of(CLAIM));
        when(files.selectById(CLAIM.fileId())).thenReturn(file);
        when(client.extract(file)).thenThrow(new IOException("endpoint unavailable"));

        reviews.reviewNext();

        verifyNoInteractions(decisions);
        verify(jdbc).queryForList(anyString(), eq(Boolean.class), eq(6), eq(2), eq(CLAIM.userId()), eq(CLAIM.token()));
    }

    @Test
    void unavailableConfigurationPausesTheAutomaticQueueWithoutConsumingAnAttempt() {
        reviews.reviewNext();
        verifyNoInteractions(jdbc, files, decisions);
    }

    @Test
    void authorizedAdminImmediatelyReturnsAiRejectionAndRecordsTheInitiator() throws Exception {
        readyToClaim(List.of(CLAIM));
        when(client.extract(file)).thenReturn(new ExtractedIdentity("李晓明", null));
        when(decisions.completeAutomatic(CLAIM, false, IdentityReviewService.MISSING_IDENTITY, 10L))
                .thenReturn(true);

        var result = reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator("manage_user", "manage_user_status"));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isEqualTo(
                new IdentityReviewService.Outcome("rejected", IdentityReviewService.MISSING_IDENTITY));
        verify(decisions).completeAutomatic(CLAIM, false, IdentityReviewService.MISSING_IDENTITY, 10L);
        verify(jdbc, never()).queryForList(anyString(), eq(Boolean.class),
                eq(6), eq(2), eq(CLAIM.userId()), eq(CLAIM.token()));
    }

    @Test
    void reviewRequiresStatusPermissionAndTheCurrentStudentMaterial() {
        var operator = operator("manage_user", "manage_user_status");
        assertThat(reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator("manage_user")).getCode())
                .isEqualTo(403);
        Users target = pendingTarget();
        target.setRole("department");
        assertThat(reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator).getCode()).isEqualTo(403);
        target.setRole("student");
        assertThat(reviews.reviewNow(CLAIM.userId(), 999L, operator).getCode()).isEqualTo(409);

        verifyNoInteractions(jdbc, files, client, decisions);
    }

    @Test
    void activeClaimOrMissingConfigurationDoesNotReadImage() {
        var operator = operator("manage_user", "manage_user_status");
        pendingTarget();
        assertThat(reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator).getCode()).isEqualTo(503);
        readyToClaim(List.of());
        assertThat(reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator).getCode()).isEqualTo(423);

        verifyNoInteractions(files, decisions);
    }

    @ParameterizedTest
    @CsvSource({"true, 2 分钟后会自动重试", "false, 重试次数已用完"})
    void providerFailureReportsWhetherAnotherAttemptWasScheduled(boolean scheduled, String message) throws Exception {
        readyToClaim(List.of(CLAIM));
        when(client.extract(file)).thenThrow(new IOException("provider detail"));
        when(jdbc.queryForList(anyString(), eq(Boolean.class), eq(6), eq(2), eq(CLAIM.userId()), eq(CLAIM.token())))
                .thenReturn(List.of(scheduled));

        var result = reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator("manage_user", "manage_user_status"));

        assertThat(result.getCode()).isEqualTo(503);
        assertThat(result.getMsg()).contains(message, "人工审核").doesNotContain("provider detail");
        verifyNoInteractions(decisions);
    }

    @Test
    void failedSupersededClaimDoesNotReportThatAnotherAttemptWasScheduled() throws Exception {
        readyToClaim(List.of(CLAIM));
        when(client.extract(file)).thenThrow(new IOException("endpoint unavailable"));

        var result = reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator("manage_user", "manage_user_status"));

        assertThat(result.getCode()).isEqualTo(409);
        verifyNoInteractions(decisions);
    }

    @Test
    void replacedApplicationCannotBeReportedAsApprovedByTheOldClaim() throws Exception {
        readyToClaim(List.of(CLAIM));
        when(client.extract(file)).thenReturn(new ExtractedIdentity("李晓明", "001234"));

        var result = reviews.reviewNow(CLAIM.userId(), CLAIM.fileId(), operator("manage_user", "manage_user_status"));

        assertThat(result.getCode()).isEqualTo(409);
        verify(decisions).completeAutomatic(CLAIM, true, IdentityReviewService.APPROVED, 10L);
        verify(jdbc).update(anyString(), eq(CLAIM.userId()), eq(CLAIM.token()));
    }

    private Users pendingTarget() {
        var target = new Users();
        target.setUserId(CLAIM.userId());
        target.setRole("student");
        target.setAccountStatus("pending");
        target.setStudentCardFileId(CLAIM.fileId());
        when(users.selectById(CLAIM.userId())).thenReturn(target);
        return target;
    }

    private void readyToClaim(List<IdentityReviewClaim> claims) {
        pendingTarget();
        when(client.isEnabled()).thenReturn(true);
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<IdentityReviewClaim>>any(),
                anyString(), eq(6), eq(CLAIM.userId()), eq(CLAIM.fileId()))).thenReturn(claims);
        when(files.selectById(CLAIM.fileId())).thenReturn(file);
    }

    private UserProfileVO operator(String... permissions) {
        var user = new UserProfileVO();
        user.setUserId(10L);
        user.setUserAccount("reviewer");
        user.setRole("stu_admin");
        user.setAccountStatus("normal");
        user.setPermissions(List.of(permissions));
        return user;
    }
}
