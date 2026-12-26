package com.safesend.wallet.domain;

import com.safesend.wallet.enums.AuditOutcome;
import com.safesend.wallet.enums.RefusalReason;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Who did what to which record, with what result. IDs and codes only. */
public record AuditEntry(Instant occurredAt, String actor, String action, String entityType, UUID entityId,
        AuditOutcome outcome, Optional<RefusalReason> reason, UUID correlationId) {

    public static AuditEntry refused(UUID userId, String action, String entityType, UUID entityId, RefusalReason reason,
            UUID correlationId) {
        return new AuditEntry(Instant.now(), userId.toString(), action, entityType, entityId, AuditOutcome.REFUSED,
                Optional.of(reason), correlationId);
    }
}
