package com.safesend.wallet.service;

import com.safesend.wallet.domain.FraudDecision;

public interface SettlementService {

    /**
     * Completes, rejects or holds the transfer. A repeated event, or a decision for a transfer that is no longer
     * PENDING, only adds an audit entry.
     *
     * @throws RuntimeException if the decision cannot be applied. Nothing is changed, and the caller must try again.
     */
    void settle(FraudDecision decision);
}
