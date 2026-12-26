package com.safesend.wallet.dto;

import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.enums.TransferStatus;
import java.time.Instant;
import java.util.UUID;

/** Amounts are text, because many JSON parsers turn numbers into floats. */
public record TransferResponse(UUID id, UUID senderAccountId, String recipientAccountNumber, String amount,
        String currency, TransferStatus status, Instant createdAt) {

    public static TransferResponse of(Transfer transfer, AccountNumber recipientNumber) {
        return new TransferResponse(transfer.id(), transfer.senderAccountId(), recipientNumber.toString(),
                transfer.amount().toString(), Money.CURRENCY, transfer.status(), transfer.createdAt());
    }
}
