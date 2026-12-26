package com.safesend.wallet.entity;

import com.safesend.wallet.enums.AuditOutcome;
import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.domain.AuditEntry;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "audit_log")
public class AuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Instant occurredAt;
    private String actor;
    private String action;
    private String entityType;
    private UUID entityId;
    @Enumerated(EnumType.STRING)
    private AuditOutcome outcome;
    @Enumerated(EnumType.STRING)
    private RefusalReason reasonCode;
    private UUID correlationId;

    protected AuditEntity() { }

    public AuditEntity(AuditEntry entry) {
        occurredAt = entry.occurredAt();
        actor = entry.actor();
        action = entry.action();
        entityType = entry.entityType();
        entityId = entry.entityId();
        outcome = entry.outcome();
        reasonCode = entry.reason().orElse(null);
        correlationId = entry.correlationId();
    }
}
