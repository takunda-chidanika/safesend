package com.safesend.cases.domain;

import com.safesend.cases.enums.WrittenBy;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What happened and what to check, in words. It helps the analyst and decides nothing. A new summary comes only from
 * {@link #receive}, which checks it. The constructor takes a stored one as it is, so that a stricter rule never makes
 * an old case unreadable.
 */
public record Summary(WrittenBy writtenBy, String whatHappened, List<SummaryReason> reasons, List<String> whatToCheck,
        Instant createdAt) {

    /** Control characters, which PostgreSQL or a log viewer cannot show, and halves of a character. */
    private static final Pattern NOT_TEXT = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\n\\r\\t]]");

    /** The limits that fraud and this service agreed on. The text is not trusted, because an AI may have written it. */
    public static Summary receive(WrittenBy writtenBy, String whatHappened, List<SummaryReason> reasons,
            List<String> whatToCheck, Instant createdAt) {
        checkText("whatHappened", whatHappened, 600);
        checkSize("reasons", reasons, 10);
        for (SummaryReason reason : reasons) {
            checkText("code", reason.code(), 50);
            checkText("explanation", reason.explanation(), 300);
        }
        checkSize("whatToCheck", whatToCheck, 3);
        whatToCheck.forEach(point -> checkText("whatToCheck", point, 200));
        return new Summary(writtenBy, whatHappened, List.copyOf(reasons), List.copyOf(whatToCheck), createdAt);
    }

    private static void checkText(String field, String text, int most) {
        if (text.isEmpty() || text.codePointCount(0, text.length()) > most || NOT_TEXT.matcher(text).find()) {
            throw new NoSummary("the answer has a missing or wrong " + field);
        }
    }

    private static void checkSize(String field, List<?> entries, int most) {
        if (entries.isEmpty() || entries.size() > most) {
            throw new NoSummary("the answer has a wrong number of " + field);
        }
    }

    /** So that a summary cannot reach the log by accident. */
    @Override
    public String toString() {
        return "Summary";
    }
}
