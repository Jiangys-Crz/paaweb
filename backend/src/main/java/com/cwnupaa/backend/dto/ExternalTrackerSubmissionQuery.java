package com.cwnupaa.backend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

public record ExternalTrackerSubmissionQuery(
        @Positive Integer page,
        @Positive @Max(100) Integer size,
        @Size(max = 20) List<@NotBlank @Size(max = 64) String> sources,
        @Size(max = 100) String problemId,
        @Size(max = 200) String keyword,
        @PositiveOrZero Integer minDiff,
        @PositiveOrZero Integer maxDiff,
        @Size(max = 200) String tags,
        LocalDate startTime,
        LocalDate endTime) {
}
