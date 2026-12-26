package com.safesend.wallet.entity;

import com.safesend.wallet.domain.LedgerEntry;
import com.safesend.wallet.enums.LedgerDirection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ledger_entries")
public class LedgerEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private UUID transferId;
    private UUID accountId;
    @Enumerated(EnumType.STRING)
    private LedgerDirection direction;
    private BigDecimal amount;
    private Instant createdAt;

    protected LedgerEntity() { }

    public LedgerEntity(LedgerEntry entry) {
        transferId = entry.transferId();
        accountId = entry.accountId();
        direction = entry.direction();
        amount = entry.amount().amount();
        createdAt = entry.createdAt();
    }
}
