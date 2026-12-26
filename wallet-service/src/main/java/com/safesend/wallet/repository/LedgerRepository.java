package com.safesend.wallet.repository;

import com.safesend.wallet.domain.LedgerEntry;
import com.safesend.wallet.entity.LedgerEntity;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LedgerRepository {

    private final LedgerJpaRepository rows;

    LedgerRepository(LedgerJpaRepository rows) {
        this.rows = rows;
    }

    /** Refuses to run without the caller's transaction, because an entry must never outlive a failed payment. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(LedgerEntry entry) {
        rows.save(new LedgerEntity(entry));
    }
}
