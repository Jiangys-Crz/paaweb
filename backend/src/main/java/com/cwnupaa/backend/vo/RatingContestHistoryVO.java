package com.cwnupaa.backend.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record RatingContestHistoryVO(long boardId, String contestName, LocalDateTime date, BigDecimal rank,
                                     int participants, int oldRating, int newRating, int maxRating, String groupName) {}
