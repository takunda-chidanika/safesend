package com.safesend.cases.repository;

import com.safesend.cases.entity.SetAsideEventEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

interface SetAsideEventJpaRepository extends Repository<SetAsideEventEntity, UUID> {

    interface Content {

        String getTopic();

        int getPartition();

        long getOffset();

        byte[] getKey();

        byte[] getValue();
    }

    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO set_aside_events (id, service, original_topic, original_partition, original_offset, reason,
                set_aside_at, correlation_id, message_key, value)
            VALUES (:id, :service, :topic, :partition, :offset, :reason, :setAsideAt, :correlationId,
                CAST(:key AS bytea), CAST(:content AS bytea))
            ON CONFLICT (service, original_topic, original_partition, original_offset, sha256(message_key), sha256(value))
            DO NOTHING""", nativeQuery = true)
    int insertIfAbsent(UUID id, String service, String topic, int partition, long offset, String reason,
            Instant setAsideAt, UUID correlationId, byte[] key, byte[] content);

    @Query("""
            SELECT e FROM SetAsideEventEntity e
            ORDER BY CASE WHEN e.requestedAt IS NULL THEN 0 ELSE 1 END, e.setAsideAt DESC, e.id""")
    List<SetAsideEventEntity> findOpenFirst(Limit limit);

    long countByRequestedAtIsNull();

    /** Waits for another click on the same event, and then sees it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM SetAsideEventEntity e WHERE e.id = :id")
    Optional<SetAsideEventEntity> lockById(UUID id);

    @Query("""
            SELECT e.id FROM SetAsideEventEntity e
            WHERE e.requestedAt IS NOT NULL AND e.sentAt IS NULL ORDER BY e.requestedAt, e.id""")
    List<UUID> findRequested();

    /** Not if it was sent since the list was read, for example by another copy of this service. */
    @Query(value = """
            SELECT original_topic AS "topic", original_partition AS "partition", original_offset AS "offset",
                message_key AS "key", value AS "value"
            FROM set_aside_events WHERE id = :id AND sent_at IS NULL""", nativeQuery = true)
    Optional<Content> findContent(UUID id);

    @Transactional
    @Modifying
    @Query("UPDATE SetAsideEventEntity e SET e.sentAt = :now WHERE e.id = :id")
    void markSent(UUID id, Instant now);

    @Transactional
    @Modifying
    @Query("DELETE FROM SetAsideEventEntity e WHERE e.setAsideAt <= :time")
    int deleteSetAsideUntil(Instant time);
}
