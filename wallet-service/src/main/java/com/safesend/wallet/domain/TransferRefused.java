package com.safesend.wallet.domain;

import com.safesend.wallet.enums.RefusalReason;

/** A business rule said no. Nothing was changed. */
public class TransferRefused extends RuntimeException {

    private final RefusalReason reason;

    public TransferRefused(RefusalReason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public RefusalReason reason() {
        return reason;
    }
}
