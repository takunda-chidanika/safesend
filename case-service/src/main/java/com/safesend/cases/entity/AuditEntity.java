package com.safesend.cases.entity;

import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.domain.AuditEntry;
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
