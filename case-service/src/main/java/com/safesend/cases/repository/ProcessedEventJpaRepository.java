package com.safesend.cases.repository;

import com.safesend.cases.entity.ProcessedEventEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface ProcessedEventJpaRepository extends Repository<ProcessedEventEntity, UUID> {

    /** Catching a broken unique rule instead would not work: PostgreSQL refuses the rest of that transaction. */
    @Modifying
    @Query(value = """
            INSERT INTO processed_events (event_id, transfer_id, processed_at) VALUES (:eventId, :transferId, :now)
            ON CONFLICT DO NOTHING""", nativeQuery = true)
    int insertIfAbsent(UUID eventId, UUID transferId, Instant now);

    Optional<ProcessedEventEntity> findById(UUID eventId);
}
