package com.safesend.wallet.domain;

import com.safesend.wallet.enums.TransferStatus;
import java.util.UUID;

/** A payment whose first event is sent again, for the given time. The correlation ID is that of the event. */
public record ResentTransfer(UUID transferId, UUID correlationId, int resends, TransferStatus status) { }
