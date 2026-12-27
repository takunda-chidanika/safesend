package com.safesend.cases.repository;

import com.safesend.cases.entity.ProcessedEventEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Remembers handled events, because Kafka may deliver one more than once. */
@Repository
public class ProcessedEventRepository {

    private final ProcessedEventJpaRepository rows;

    ProcessedEventRepository(ProcessedEventJpaRepository rows) {
        this.rows = rows;
    }

    /**
     * Saves the event if it is new, and returns the transfer that its ID belongs to. For a repeat that is the same
     * transfer. Refuses to run without the caller's transaction: saved on its own, an event whose case then failed
     * would look handled.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID remember(UUID eventId, UUID transferId) {
        if (rows.insertIfAbsent(eventId, transferId, Instant.now()) == 1) {
            return transferId;
        }
        return rows.findById(eventId).map(ProcessedEventEntity::getTransferId).orElseThrow();
    }
}
