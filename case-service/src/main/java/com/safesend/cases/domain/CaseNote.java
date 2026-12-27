package com.safesend.cases.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Why an analyst decided, in their own words and without the spaces around it. An account number has 10 digits, so a
 * note with 10 digits in a row is refused. So are neighbouring groups of digits that add up to 10, such as
 * 1000 000 002. This stops mistakes, not someone who wants to hide a number.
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
    /** Spaces, hyphens and invisible characters between two groups of one number. */
    private static final Pattern SEPARATOR = Pattern.compile("[\\s\\p{Z}\\p{Pd}\\p{Cf}\\u2212]{1,3}");

    public CaseNote {
        text = trimmed(text);
        if (text.isEmpty() || text.codePointCount(0, text.length()) > MAX_CHARACTERS) {
            throw new InvalidNote("must have 1 to 500 characters");
        }
        if (NOT_TEXT.matcher(text).find()) {
            throw new InvalidNote("must be plain text without control characters");
        }
        if (mayHoldAnAccountNumber(text)) {
            throw new InvalidNote("must not hold a number with 10 digits, because it could be an account number");
        }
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
