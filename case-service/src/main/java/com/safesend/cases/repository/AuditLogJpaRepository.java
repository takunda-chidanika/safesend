package com.safesend.cases.repository;

import com.safesend.cases.entity.AuditEntity;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

interface AuditLogJpaRepository extends Repository<AuditEntity, Long> {

    @Transactional
    void save(AuditEntity entry);
}
