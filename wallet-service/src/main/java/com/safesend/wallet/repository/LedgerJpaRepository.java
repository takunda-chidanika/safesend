package com.safesend.wallet.repository;

import com.safesend.wallet.entity.LedgerEntity;
import org.springframework.data.repository.Repository;

interface LedgerJpaRepository extends Repository<LedgerEntity, Long> {

    void save(LedgerEntity entry);
}
