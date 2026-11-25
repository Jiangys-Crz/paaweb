package com.cwnupaa.backend.dto;

public record IdentityReviewClaim(Long userId, Long fileId, String realName, String numberId, String token) {
}
