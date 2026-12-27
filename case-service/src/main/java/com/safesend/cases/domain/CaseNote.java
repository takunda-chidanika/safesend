package com.safesend.cases.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Why an analyst decided, in their own words. A new note comes only from {@link #write}, which applies the rules. The
 * constructor takes a stored note as it is, so that a stricter rule never makes an old case unreadable.
 */
public record CaseNote(String text) {

    private static final int MAX_CHARACTERS = 500;
    private static final int ACCOUNT_NUMBER_DIGITS = 10;
    /** Control characters, which PostgreSQL or a log viewer cannot show, and halves of a character. */
    private static final Pattern NOT_TEXT = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\n\\r\\t]]");
    /** Dates such as 2026-12-27 are common in notes. With an hour behind them they would have 10 digits. */
    private static final Pattern DATE = Pattern.compile(
            "(?<!\\p{Nd})(19|20)[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])(?!\\p{Nd})");
    private static final Pattern DIGITS = Pattern.compile("\\p{Nd}+");
    /** Spaces, hyphens and invisible characters between two groups of one number, however many. */
    private static final Pattern SEPARATOR = Pattern.compile("[\\s\\p{Z}\\p{Pd}\\p{Cf}\\u2212]+");
    /** A letter, digit, punctuation mark or symbol, except the few that show nothing. */
    private static final Pattern VISIBLE = Pattern.compile(
            "[\\p{L}\\p{N}\\p{P}\\p{S}&&[^\\u115F\\u1160\\u2800\\u3164\\uFFA0]]");

    /**
     * Removes the spaces around the input and checks it. An account number has 10 digits, so 10 digits in a row are
     * refused. So are neighbouring groups of digits that add up to 10, such as 1000 000 002. This stops mistakes, not
     * someone who wants to hide a number.
     */
    public static CaseNote write(String input) {
        String text = trimmed(input);
        if (text.isEmpty() || text.codePointCount(0, text.length()) > MAX_CHARACTERS) {
            throw new InvalidNote("must have 1 to 500 characters");
        }
        if (NOT_TEXT.matcher(text).find()) {
            throw new InvalidNote("must be plain text without control characters");
        }
        if (!VISIBLE.matcher(text).find()) {
            throw new InvalidNote("must have at least one visible character");
        }
        if (mayHoldAnAccountNumber(text)) {
            throw new InvalidNote("must not hold a number with 10 digits, because it could be an account number");
        }
        return new CaseNote(text);
    }

    /** Also removes spaces that String.strip() keeps, such as the one that does not break a line. */
    private static String trimmed(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isSpace(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character);
    }

    private static boolean mayHoldAnAccountNumber(String text) {
        String withoutDates = DATE.matcher(text).replaceAll("date");
        List<Integer> neighbours = new ArrayList<>();
        int previousEnd = 0;
        Matcher group = DIGITS.matcher(withoutDates);
        while (group.find()) {
            if (!SEPARATOR.matcher(withoutDates.substring(previousEnd, group.start())).matches()) {
                neighbours.clear();
            }
            neighbours.add(withoutDates.codePointCount(group.start(), group.end()));
            if (lastGroupsAddUpToAnAccountNumber(neighbours)) {
                return true;
            }
            previousEnd = group.end();
        }
        return false;
    }

    private static boolean lastGroupsAddUpToAnAccountNumber(List<Integer> groups) {
        int digits = 0;
        for (int i = groups.size() - 1; i >= 0 && digits < ACCOUNT_NUMBER_DIGITS; i--) {
            digits += groups.get(i);
        }
        return digits == ACCOUNT_NUMBER_DIGITS;
    }

    /** So that a note cannot reach the log by accident. */
    @Override
    public String toString() {
        return "CaseNote";
    }
}
