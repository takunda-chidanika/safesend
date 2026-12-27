package com.safesend.cases.entity;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.enums.CaseStatus;
import com.safesend.cases.enums.DecidedBy;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Only for reading. A new case is saved by an INSERT that can meet an existing one, see CaseJpaRepository. */
@Entity
@Table(name = "cases")
public class CaseEntity {

    @Id
    private UUID id;
    private UUID transferId;
    private UUID senderAccountId;
    private UUID recipientAccountId;
    private BigDecimal amount;
    private Integer score;
    private String[] reasons;
    @Enumerated(EnumType.STRING)
    private DecidedBy decidedBy;
    private UUID correlationId;
    @Enumerated(EnumType.STRING)
    private CaseStatus status;
    private Instant heldSince;
    private Instant openedAt;

    protected CaseEntity() { }

    public ReviewCase toDomain() {
        var payment = new HeldPayment(transferId, senderAccountId, recipientAccountId, new Money(amount),
                Optional.ofNullable(score), List.of(reasons), decidedBy);
        return new ReviewCase(id, payment, correlationId, status, heldSince, openedAt);
    }
}
