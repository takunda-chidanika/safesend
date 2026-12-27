package com.safesend.wallet.service;

import com.safesend.wallet.domain.TransferDecision;

public interface SettlementService {

    /**
     * Completes, rejects or holds the transfer. Fraud decides only about a PENDING transfer, an analyst about any that
     * is not finished. A repeated event, or a decision that comes too late, only adds an audit entry.
     *
     * @throws com.safesend.wallet.domain.WrongEvent if the decision itself is wrong, so it can never be applied
     * @throws RuntimeException if anything else fails. Nothing is changed, and the caller must try again.
     */
    void settle(TransferDecision decision);
}
