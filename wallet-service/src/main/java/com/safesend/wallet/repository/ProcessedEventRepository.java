package com.safesend.wallet.repository;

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
     * Returns false if the event was handled before. Refuses to run without the caller's transaction: saved on its
     * own, an event whose change then failed would never be handled.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean addIfNew(UUID eventId) {
        return rows.insertIfAbsent(eventId, Instant.now()) == 1;
    }
}
