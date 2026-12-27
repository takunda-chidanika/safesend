package com.safesend.wallet.domain;

import com.safesend.wallet.enums.Resolution;
import java.util.UUID;

/**
 * What an analyst decided about one transfer. It counts until the transfer is finished, also while it is PENDING,
 * because this decision can arrive before the one from fraud.
 */
public record AnalystDecision(UUID eventId, UUID correlationId, UUID transferId, UUID senderAccountId,
        UUID recipientAccountId, Money amount, Resolution resolution, UUID resolvedBy) implements TransferDecision {

    @Override
    public String actor() {
        return resolvedBy.toString();
    }

    @Override
    public String action() {
        return "APPLY_ANALYST_DECISION";
    }

    @Override
    public boolean canChange(Transfer transfer) {
        return !transfer.isFinished();
    }

    @Override
    public Transfer applyTo(Transfer transfer) {
        return switch (resolution) {
            case APPROVE -> transfer.approveByAnalyst();
            case REJECT -> transfer.rejectByAnalyst();
        };
    }
}
