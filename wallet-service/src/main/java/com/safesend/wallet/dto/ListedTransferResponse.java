package com.safesend.wallet.dto;

import com.safesend.wallet.domain.ListedTransfer;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.enums.TransferDirection;
import com.safesend.wallet.enums.TransferStatus;
import java.time.Instant;
import java.util.UUID;

/** The account ID is the customer's own. Of the other account only the masked number is shown. */
public record ListedTransferResponse(UUID id, TransferDirection direction, UUID accountId, String otherAccountNumber,
        String amount, String currency, TransferStatus status, Instant occurredAt) {

    static ListedTransferResponse of(ListedTransfer transfer) {
        return new ListedTransferResponse(transfer.id(), transfer.direction(), transfer.accountId(),
                transfer.otherAccountNumber().toString(), transfer.amount().toString(), Money.CURRENCY,
                transfer.status(), transfer.occurredAt());
    }
}
