package com.safesend.wallet.domain;

import com.safesend.wallet.enums.Decision;
import java.util.UUID;

/** What fraud decided about one transfer. It counts only once, while the transfer is PENDING. */
public record FraudDecision(UUID eventId, UUID correlationId, UUID transferId, UUID senderAccountId,
        UUID recipientAccountId, Money amount, Decision decision) implements TransferDecision {

    @Override
    public String actor() {
        return "fraud-service";
    }

    @Override
    public String action() {
        return "APPLY_FRAUD_DECISION";
    }

    @Override
    public boolean canChange(Transfer transfer) {
        return transfer.isPending();
    }

    @Override
    public Transfer applyTo(Transfer transfer) {
        return switch (decision) {
            case APPROVE -> transfer.complete();
            case BLOCK -> transfer.reject();
            case REVIEW -> transfer.holdForReview();
        };
    }
}
