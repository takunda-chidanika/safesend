package com.safesend.wallet.entity;

import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.enums.TransferStatus;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transfers")
public class TransferEntity {

    @Id
    private UUID id;
    private UUID senderAccountId;
    private UUID recipientAccountId;
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    private TransferStatus status;
    private String idempotencyKey;
    private Instant createdAt;

    protected TransferEntity() { }

    public TransferEntity(Transfer transfer) {
        id = transfer.id();
        senderAccountId = transfer.senderAccountId();
        recipientAccountId = transfer.recipientAccountId();
        amount = transfer.amount().amount();
        status = transfer.status();
        idempotencyKey = transfer.idempotencyKey();
        createdAt = transfer.createdAt();
    }

    public void setStatus(TransferStatus status) {
        this.status = status;
    }

    public Transfer toDomain() {
        return new Transfer(id, senderAccountId, recipientAccountId, new Money(amount), status, idempotencyKey, createdAt);
    }
}
