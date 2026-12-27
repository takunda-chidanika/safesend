package com.safesend.cases.dto;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.enums.CaseStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One line of the list. It names no account and no transfer, because reading the list is not in the audit log. */
public record CaseSummary(UUID id, String amount, String currency, Integer score, List<String> reasons,
        CaseStatus status, Instant heldSince, Instant openedAt) {

    static CaseSummary of(ReviewCase found) {
        HeldPayment payment = found.payment();
        return new CaseSummary(found.id(), payment.amount().toString(), Money.CURRENCY, payment.score().orElse(null),
                payment.reasons(), found.status(), found.heldSince(), found.openedAt());
    }
}
