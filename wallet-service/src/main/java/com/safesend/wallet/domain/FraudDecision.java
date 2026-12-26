package com.safesend.wallet.domain;

import com.safesend.wallet.enums.Decision;
import java.util.UUID;

/** What fraud decided about one transfer, with the details that it saw. */
public record FraudDecision(UUID eventId, UUID correlationId, UUID transferId, UUID senderAccountId,
        UUID recipientAccountId, Money amount, Decision decision) {

    public boolean matches(Transfer transfer) {
        return transferId.equals(transfer.id())
                && senderAccountId.equals(transfer.senderAccountId())
                && recipientAccountId.equals(transfer.recipientAccountId())
                && amount.equals(transfer.amount());
    }
}
