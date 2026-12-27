package com.safesend.cases.enums;

/** Everything but OPEN is final, because the money may already have moved. */
public enum CaseStatus {
    OPEN, APPROVED, REJECTED
}
