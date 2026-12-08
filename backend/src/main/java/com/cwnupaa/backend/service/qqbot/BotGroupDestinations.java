package com.cwnupaa.backend.service.qqbot;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Digit grouping used in QQ invitations. The original message remains available as evidence for the model. */
final class BotGroupDestinations {
    private static final Pattern DATE_TEXT = Pattern.compile("(?<![0-9])(?:19|20)[0-9]{2}[-/.年](?:0?[1-9]|1[0-2])[-/.月](?:0?[1-9]|[12][0-9]|3[01])日?(?![0-9])");
    private static final Pattern FORMATTED = Pattern.compile("(?<![0-9])[0-9]{1,4}(?:[\\h()\\-]++[0-9]{1,4}(?![0-9]))++");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern DIGITS_AND_SEPARATORS = Pattern.compile("[0-9\\h()\\-]+");
    private static final Pattern SMALL_PIECE = Pattern.compile("[-(]?([0-9]{1,4})[)-]?");
    private static final Pattern SEPARATORS = Pattern.compile("[\\h()\\-]+");

    static String normalized(String source) {
        StringBuilder width=null;
        for (int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            char numeric=c>='０' && c<='９' ? (char)('0'+c-'０') : switch(c) {
                case '（' -> '(';
                case '）' -> ')';
                case '－','–','‑' -> '-';
                case '　' -> ' ';
                default -> c;
            };
            if (numeric!=c) {
                if (width==null) width=new StringBuilder(source);
                width.setCharAt(i,numeric);
            }
        }
        String text=width==null ? source : width.toString();
        var formatted=FORMATTED.matcher(text);
        if (!formatted.find()) return text;
        StringBuilder result=new StringBuilder(text.length());
        do {
            String block=formatted.group();
            String digits=SEPARATORS.matcher(block).replaceAll("");
            String replacement=digits.length()>=5 ? digits : block;
            formatted.appendReplacement(result,Matcher.quoteReplacement(replacement));
        } while (formatted.find());
        return formatted.appendTail(result).toString();
    }

    static String screenedPiece(String source) {
        return piece(DATE_TEXT.matcher(source).replaceAll(" "));
    }

    static String piece(String source) {
        String text=normalized(source).strip();
        var part=SMALL_PIECE.matcher(text);
        return part.matches() ? part.group(1) : text;
    }

    static boolean containsUsableNumber(String text) {
        var numbers=DIGITS.matcher(text);
        while (numbers.find()) if (BotAdFragments.bareNumber(numbers.group())) return true;
        return false;
    }

    static boolean isOnlyNumber(String value) {
        return DIGITS_AND_SEPARATORS.matcher(normalized(value).strip()).matches();
    }

    static boolean unusableNumberOnly(String text) {
        String value=piece(text);
        return DIGITS.matcher(value).matches() && value.length()>=5 && !BotAdFragments.bareNumber(value);
    }

    private BotGroupDestinations() {}
}
