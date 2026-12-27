package com.safesend.wallet.domain;

import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.enums.TransferStatus;
import java.time.Instant;
import java.util.UUID;

public record Transfer(UUID id, UUID senderAccountId, UUID recipientAccountId, Money amount, TransferStatus status,
        String idempotencyKey, Instant createdAt) {

    public Transfer {
        if (amount.isZero()) {
            throw new IllegalArgumentException("A transfer needs an amount");
        }
        if (senderAccountId.equals(recipientAccountId)) {
            throw new TransferRefused(RefusalReason.SAME_ACCOUNT);
        }
    }

    public static Transfer request(UUID senderAccountId, UUID recipientAccountId, Money amount, String idempotencyKey,
            Instant now) {
        return new Transfer(UUID.randomUUID(), senderAccountId, recipientAccountId, amount, TransferStatus.PENDING,
                idempotencyKey, now);
    }

    public boolean isPending() {
        return status == TransferStatus.PENDING;
    }

    /** Its money has moved or was released, so it never changes again. */
    public boolean isFinished() {
        return status == TransferStatus.COMPLETED || status == TransferStatus.REJECTED;
    }

    public Transfer complete() {
        return decided(TransferStatus.COMPLETED);
    }

    public Transfer reject() {
        return decided(TransferStatus.REJECTED);
    }

    public Transfer holdForReview() {
        return decided(TransferStatus.IN_REVIEW);
    }

    /** Allowed for a PENDING transfer too, because the analyst's decision can arrive before fraud's. */
    public Transfer approveByAnalyst() {
        return decidedByAnalyst(TransferStatus.COMPLETED);
    }

    public Transfer rejectByAnalyst() {
        return decidedByAnalyst(TransferStatus.REJECTED);
    }

    private Transfer decided(TransferStatus next) {
        if (!isPending()) {
            throw new IllegalStateException("Fraud decides only about a pending transfer");
        }
        return with(next);
    }

    private Transfer decidedByAnalyst(TransferStatus next) {
        if (isFinished()) {
            throw new IllegalStateException("A finished transfer never changes");
        }
        return with(next);
    }

    private Transfer with(TransferStatus next) {
        return new Transfer(id, senderAccountId, recipientAccountId, amount, next, idempotencyKey, createdAt);
    }
}
