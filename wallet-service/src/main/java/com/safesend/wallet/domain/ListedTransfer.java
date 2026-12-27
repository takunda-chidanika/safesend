package com.safesend.wallet.domain;

import com.safesend.wallet.enums.TransferDirection;
import com.safesend.wallet.enums.TransferStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer as the owner of one of its two accounts sees it. For the sender it occurred when it was requested, for the
 * recipient when the money arrived.
 */
public record ListedTransfer(UUID id, TransferDirection direction, UUID accountId, AccountNumber otherAccountNumber,
        Money amount, TransferStatus status, Instant occurredAt) { }
