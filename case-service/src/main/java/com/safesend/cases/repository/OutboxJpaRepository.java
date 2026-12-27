package com.safesend.cases.repository;

import com.safesend.cases.entity.OutboxEntity;
import org.springframework.data.repository.Repository;

interface OutboxJpaRepository extends Repository<OutboxEntity, Long> {

    void save(OutboxEntity event);
}
