package com.safesend.cases.repository;

import com.safesend.cases.domain.CaseDecision;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.entity.OutboxEntity;
import com.safesend.cases.enums.Resolution;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes events in the shape of contracts/case.resolved.v1.schema.json. Never the note, or that one exists.
 *
 * <p>PostgreSQL hands out the IDs before the commit, so ID 6 can become visible and leave before ID 5. In the wallet the
 * lock on the sender's account prevents that for one sender. There is no such lock here, and none is needed: a transfer
 * has one case, and a case one event. Two events of one sender are about two different payments, so their order means
 * nothing. ID 5 is still sent, because the relay looks for unsent rows and not for the next ID.
 */
@Repository
public class OutboxRepository {

    private static final String RESOLVED = "case.resolved";

    private final OutboxJpaRepository rows;
    private final JsonMapper json;

    OutboxRepository(OutboxJpaRepository rows, JsonMapper json) {
        this.rows = rows;
        this.json = json;
    }

    /** Refuses to run without the caller's transaction, because an event must never outlive a failed change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addCaseResolved(ReviewCase resolved, Resolution resolution) {
        HeldPayment payment = resolved.payment();
        CaseDecision decision = resolved.decision().orElseThrow();
        var event = new Envelope(UUID.randomUUID(), RESOLVED, 1, decision.decidedAt(), resolved.correlationId(),
                new Resolved(resolved.id(), payment.transferId(), payment.senderAccountId(), payment.recipientAccountId(),
                        payment.amount().toString(), Money.CURRENCY, resolution, decision.analystId()));
        rows.save(new OutboxEntity(event.eventId(), RESOLVED, payment.senderAccountId().toString(),
                json.writeValueAsString(event), decision.decidedAt()));
    }

    /**
     * Lets the relay send the decision about this case once more, as the same event. Returns false, and changes nothing,
     * if it was sent after this time or still waits to be sent.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean resendCaseResolved(UUID caseId, Instant sentUntil) {
        return rows.markUnsent(caseId, sentUntil) == 1;
    }

    private record Envelope(UUID eventId, String type, int version, Instant occurredAt, UUID correlationId,
            Resolved data) { }

    private record Resolved(UUID caseId, UUID transferId, UUID senderAccountId, UUID recipientAccountId, String amount,
            String currency, Resolution decision, UUID resolvedBy) { }
}
