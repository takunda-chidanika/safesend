package com.safesend.wallet.repository;

import com.safesend.wallet.entity.OutboxEntity;
import org.springframework.data.repository.Repository;

interface OutboxJpaRepository extends Repository<OutboxEntity, Long> {

    void save(OutboxEntity event);
}
