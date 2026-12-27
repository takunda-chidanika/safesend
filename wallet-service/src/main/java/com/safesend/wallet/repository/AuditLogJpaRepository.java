package com.safesend.wallet.repository;

import com.safesend.wallet.entity.AuditEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

interface AuditLogJpaRepository extends Repository<AuditEntity, Long> {

    @Transactional
    void save(AuditEntity entry);

    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code,
                correlation_id, event_position)
            VALUES (:now, 'wallet-service', 'READ_EVENT', 'EVENT', :entityId, 'REFUSED', :reasonCode,
                :correlationId, :eventPosition)
            ON CONFLICT (event_position) DO NOTHING""", nativeQuery = true)
    int insertRefusedEventIfAbsent(Instant now, UUID entityId, String reasonCode, UUID correlationId,
            String eventPosition);
}
