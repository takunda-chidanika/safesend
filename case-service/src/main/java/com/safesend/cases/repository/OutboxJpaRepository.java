package com.safesend.cases.repository;

import com.safesend.cases.entity.OutboxEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface OutboxJpaRepository extends Repository<OutboxEntity, Long> {

    void save(OutboxEntity event);

    /** A second transaction waits here, and then finds the row unsent. */
    @Modifying
    @Query(value = """
            UPDATE outbox SET sent_at = NULL
            WHERE case_id = :caseId AND topic = 'case.resolved' AND sent_at <= :sentUntil""", nativeQuery = true)
    int markUnsent(UUID caseId, Instant sentUntil);
}
