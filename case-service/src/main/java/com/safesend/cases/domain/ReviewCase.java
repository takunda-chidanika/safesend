package com.safesend.cases.domain;

import com.safesend.cases.enums.CaseStatus;
import com.safesend.cases.enums.Resolution;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One held payment on an analyst's desk. It can be held for days before the case opens, if this service was behind. */
public record ReviewCase(UUID id, HeldPayment payment, UUID correlationId, CaseStatus status, Instant heldSince,
        Instant openedAt, Optional<CaseDecision> decision) {

    public ReviewCase {
        if ((status == CaseStatus.OPEN) != decision.isEmpty()) {
            throw new IllegalArgumentException("A case is open or has a decision");
        }
    }

    public static ReviewCase open(ReviewRequest request, Instant now) {
        return new ReviewCase(UUID.randomUUID(), request.payment(), request.correlationId(), CaseStatus.OPEN,
                request.heldSince(), now, Optional.empty());
    }

    public boolean isOpen() {
        return status == CaseStatus.OPEN;
    }

    public ReviewCase resolve(Resolution resolution, UUID analystId, Instant now) {
        if (!isOpen()) {
            throw new IllegalStateException("A decision is final");
        }
        return new ReviewCase(id, payment, correlationId, statusAfter(resolution), heldSince, openedAt,
                Optional.of(new CaseDecision(analystId, now)));
    }

    public boolean wasResolvedBy(UUID analystId, Resolution resolution) {
        return status == statusAfter(resolution)
                && decision.filter(made -> made.analystId().equals(analystId)).isPresent();
    }

    private static CaseStatus statusAfter(Resolution resolution) {
        return switch (resolution) {
            case APPROVE -> CaseStatus.APPROVED;
            case REJECT -> CaseStatus.REJECTED;
        };
    }
}
