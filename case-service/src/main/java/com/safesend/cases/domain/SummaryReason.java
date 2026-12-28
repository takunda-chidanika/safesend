package com.safesend.cases.domain;

/** One fraud rule that fired, and what it means. */
public record SummaryReason(String code, String explanation) {

    /** So that a summary cannot reach the log by accident. */
    @Override
    public String toString() {
        return "SummaryReason";
    }
}
