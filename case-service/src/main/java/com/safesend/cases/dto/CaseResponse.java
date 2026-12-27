package com.safesend.cases.dto;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.enums.CaseStatus;
import com.safesend.cases.enums.DecidedBy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The amount is text, because many JSON parsers turn numbers into floats. The score is null for the old rule. */
public record CaseResponse(UUID id, UUID transferId, UUID senderAccountId, UUID recipientAccountId, String amount,
        String currency, Integer score, List<String> reasons, DecidedBy decidedBy, CaseStatus status, Instant heldSince,
        Instant openedAt) {

    public static CaseResponse of(ReviewCase found) {
        HeldPayment payment = found.payment();
        return new CaseResponse(found.id(), payment.transferId(), payment.senderAccountId(), payment.recipientAccountId(),
                payment.amount().toString(), Money.CURRENCY, payment.score().orElse(null), payment.reasons(),
                payment.decidedBy(), found.status(), found.heldSince(), found.openedAt());
    }
}
