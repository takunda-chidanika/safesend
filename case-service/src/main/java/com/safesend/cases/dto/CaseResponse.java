package com.safesend.cases.dto;

import com.safesend.cases.domain.CaseDecision;
import com.safesend.cases.domain.CaseNote;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.enums.CaseStatus;
import com.safesend.cases.enums.DecidedBy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The amount is text, because many JSON parsers turn numbers into floats. The score is null for the old rule. The last
 * three are null while the case is open.
 */
public record CaseResponse(UUID id, UUID transferId, UUID senderAccountId, UUID recipientAccountId, String amount,
        String currency, Integer score, List<String> reasons, DecidedBy decidedBy, CaseStatus status, Instant heldSince,
        Instant openedAt, Instant resolvedAt, UUID resolvedBy, String note) {

    /** Without the note, so that it cannot reach the log by accident. */
    @Override
    public String toString() {
        return "CaseResponse " + id;
    }

    public static CaseResponse of(ReviewCase found, Optional<CaseNote> note) {
        HeldPayment payment = found.payment();
        return new CaseResponse(found.id(), payment.transferId(), payment.senderAccountId(), payment.recipientAccountId(),
                payment.amount().toString(), Money.CURRENCY, payment.score().orElse(null), payment.reasons(),
                payment.decidedBy(), found.status(), found.heldSince(), found.openedAt(),
                found.decision().map(CaseDecision::decidedAt).orElse(null),
                found.decision().map(CaseDecision::analystId).orElse(null), note.map(CaseNote::text).orElse(null));
    }
}
