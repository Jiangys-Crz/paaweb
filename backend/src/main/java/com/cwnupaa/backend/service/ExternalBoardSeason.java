package com.cwnupaa.backend.service;

import com.cwnupaa.backend.entity.Term;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.Month;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

final class ExternalBoardSeason {
    private static final Pattern SEASON = Pattern.compile("([1-9][0-9]{3})-([1-9][0-9]{3})");
    private static final Pattern TERM_NAME = Pattern.compile("([1-9][0-9]{3}-[1-9][0-9]{3})(?:-[12])?");

    private ExternalBoardSeason() {}

    static String require(String value) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择外榜赛季");
        }
        String season = value.strip();
        if (!isValid(season)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "外榜赛季格式应为连续学年，例如 2025-2026");
        }
        return season;
    }

    static String fromTermName(String value) {
        if (value == null) return null;
        var match = TERM_NAME.matcher(value);
        return match.matches() && isValid(match.group(1)) ? match.group(1) : null;
    }

    static String forDate(LocalDate date, List<Term> terms) {
        // Match the school calendar first, including the first and last dates of each term.
        return terms.stream()
                .filter(term -> term.getStartTime() != null && term.getEndTime() != null
                        && !date.isBefore(term.getStartTime()) && !date.isAfter(term.getEndTime()))
                .sorted(Comparator.comparing(Term::getStartTime).thenComparing(Term::getTermId).reversed())
                .map(term -> fromTermName(term.getTermName()))
                .filter(season -> season != null)
                .findFirst()
                .orElseGet(() -> {
                    int year = date.getYear();
                    if (date.getMonth().compareTo(Month.SEPTEMBER) < 0) year--;
                    return year + "-" + (year + 1);
                });
    }

    private static boolean isValid(String season) {
        var match = SEASON.matcher(season);
        return match.matches() && Integer.parseInt(match.group(2)) == Integer.parseInt(match.group(1)) + 1;
    }
}
