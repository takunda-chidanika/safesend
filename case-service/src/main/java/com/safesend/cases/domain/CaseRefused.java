package com.safesend.cases.domain;

import com.safesend.cases.enums.RefusalReason;
import java.util.UUID;

/** A business rule said no. Nothing was changed. */
public class CaseRefused extends RuntimeException {

    private final RefusalReason reason;
    private final UUID correlationId;

    public CaseRefused(RefusalReason reason, UUID correlationId) {
        super(reason.name());
        this.reason = reason;
        this.correlationId = correlationId;
    }

    public RefusalReason reason() {
        return reason;
    }

    public UUID correlationId() {
        return correlationId;
    }
}
