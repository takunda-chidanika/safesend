package com.safesend.wallet.domain;

import java.util.UUID;

/** A decision about one transfer, with the details that its maker saw. */
public sealed interface TransferDecision permits FraudDecision, AnalystDecision {

    UUID eventId();

    UUID correlationId();

    UUID transferId();

    UUID senderAccountId();

    UUID recipientAccountId();

    Money amount();

    /** Who decided, for the audit log. */
    String actor();

    /** What the audit log calls it. */
    String action();

    /** Whether this decision still counts. If so, a true repeat of it is impossible, because the first one counted. */
    boolean canChange(Transfer transfer);

    /** The transfer with its new status. */
    Transfer applyTo(Transfer transfer);

    default boolean matches(Transfer transfer) {
        return transferId().equals(transfer.id())
                && senderAccountId().equals(transfer.senderAccountId())
                && recipientAccountId().equals(transfer.recipientAccountId())
                && amount().equals(transfer.amount());
    }
}
