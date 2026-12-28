package com.safesend.cases.dto;

import com.safesend.cases.domain.Summary;
import com.safesend.cases.enums.WrittenBy;
import java.time.Instant;
import java.util.List;

/** Text from another service, and with AI it can be wrong. A screen must say so, and must never show it as HTML. */
public record SummaryResponse(WrittenBy writtenBy, String whatHappened, List<ExplainedReason> reasons,
        List<String> whatToCheck, Instant createdAt) {

    public record ExplainedReason(String code, String explanation) { }

    static SummaryResponse of(Summary summary) {
        return new SummaryResponse(summary.writtenBy(), summary.whatHappened(), summary.reasons().stream()
                .map(reason -> new ExplainedReason(reason.code(), reason.explanation())).toList(),
                summary.whatToCheck(), summary.createdAt());
    }

    /** So that a summary cannot reach the log by accident. */
    @Override
    public String toString() {
        return "SummaryResponse";
    }
}
