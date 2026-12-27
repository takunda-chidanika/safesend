package com.safesend.wallet.service;

import com.safesend.wallet.domain.TransferDecision;

public interface SettlementService {

    /**
     * Completes, rejects or holds the transfer. Fraud decides only about a PENDING transfer, an analyst about any that
     * is not finished. A repeated event, or a decision that comes too late, only adds an audit entry.
     *
     * @throws RuntimeException if the decision cannot be applied. Nothing is changed, and the caller must try again.
     */
    void settle(TransferDecision decision);
}
