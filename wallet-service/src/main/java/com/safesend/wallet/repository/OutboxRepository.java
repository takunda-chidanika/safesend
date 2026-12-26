package com.safesend.wallet.repository;

import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.entity.OutboxEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Writes events in the shape of contracts/transfer.requested.v1.schema.json. */
@Repository
public class OutboxRepository {

    private static final String REQUESTED = "transfer.requested";

    private final OutboxJpaRepository rows;
    private final JsonMapper json;

    OutboxRepository(OutboxJpaRepository rows, JsonMapper json) {
        this.rows = rows;
        this.json = json;
    }

    /** Refuses to run without the caller's transaction, because an event must never outlive a failed change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addTransferRequested(Transfer transfer, UUID correlationId) {
        var event = new Envelope(UUID.randomUUID(), REQUESTED, 1, transfer.createdAt(), correlationId,
                new Requested(transfer.id(), transfer.senderAccountId(), transfer.recipientAccountId(),
                        transfer.amount().toString(), Money.CURRENCY));
        rows.save(new OutboxEntity(event.eventId(), REQUESTED, transfer.senderAccountId().toString(),
                json.writeValueAsString(event), transfer.createdAt()));
    }

    private record Envelope(UUID eventId, String type, int version, Instant occurredAt, UUID correlationId,
            Requested data) { }

    private record Requested(UUID transferId, UUID senderAccountId, UUID recipientAccountId, String amount,
            String currency) { }
}
