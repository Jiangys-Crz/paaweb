package com.cwnupaa.backend.service;

import java.util.Locale;
import java.util.Objects;

final class XcpcScoring {
    static final int WRONG_ATTEMPT_MINUTES = 20;

    enum Verdict { ACCEPTED, PENALIZED, NO_PENALTY }

    private XcpcScoring() {}

    static Verdict verdict(String result) {
        String normalized = Objects.requireNonNullElse(result, "").trim().toUpperCase(Locale.ROOT).replace('_', ' ');
        return switch (normalized) {
            case "ACCEPTED", "AC", "CORRECT" -> Verdict.ACCEPTED;
            case "", "CE", "COMPILE ERROR", "COMPILATION ERROR", "SE", "SYSTEM ERROR", "UNKNOWN ERROR",
                    "PENDING", "WAITING", "RUNNING", "JUDGING", "COMPILING", "FETCHED", "FROZEN",
                    "CANCELLED", "CANCELED", "IGN", "IGNORED" -> Verdict.NO_PENALTY;
            default -> Verdict.PENALIZED;
        };
    }
}
