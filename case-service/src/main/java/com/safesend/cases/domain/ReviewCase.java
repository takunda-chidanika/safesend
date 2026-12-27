package com.safesend.cases.domain;

import com.safesend.cases.enums.CaseStatus;
import java.time.Instant;
import java.util.UUID;

/** One held payment on an analyst's desk. */
public record ReviewCase(UUID id, HeldPayment payment, UUID correlationId, CaseStatus status, Instant openedAt) {

    public static ReviewCase open(ReviewRequest request, Instant now) {
        return new ReviewCase(UUID.randomUUID(), request.payment(), request.correlationId(), CaseStatus.OPEN, now);
    }
}
