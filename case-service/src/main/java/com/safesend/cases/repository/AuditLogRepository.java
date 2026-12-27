package com.safesend.cases.repository;

import com.safesend.cases.entity.AuditEntity;
import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.enums.WrongEventReason;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository {

    private final AuditLogJpaRepository rows;

    AuditLogRepository(AuditLogJpaRepository rows) {
        this.rows = rows;
    }

    /** Joins the current transaction, or saves the entry on its own when there is none. */
    public void add(AuditEntry entry) {
        rows.save(new AuditEntity(entry));
    }

    /** Does nothing if this event already has its entry. */
    public void addRefusedEventOnce(EventPosition position, WrongEventReason reason, UUID correlationId) {
        rows.insertRefusedEventIfAbsent(Instant.now(), position.id(), reason.name(), correlationId, position.toString());
    }
}
