package com.safesend.wallet.domain;

import com.safesend.wallet.enums.LedgerDirection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One half of a completed transfer. Together the two halves always add up to zero. */
public record LedgerEntry(UUID transferId, UUID accountId, LedgerDirection direction, Money amount, Instant createdAt) {

    public static List<LedgerEntry> bothSidesOf(Transfer transfer, Instant now) {
        return List.of(
                new LedgerEntry(transfer.id(), transfer.senderAccountId(), LedgerDirection.DEBIT, transfer.amount(), now),
                new LedgerEntry(transfer.id(), transfer.recipientAccountId(), LedgerDirection.CREDIT, transfer.amount(), now));
    }
}
