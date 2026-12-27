package com.safesend.cases.repository;

import com.safesend.cases.entity.AuditEntity;
import com.safesend.cases.domain.AuditEntry;
import org.springframework.stereotype.Repository;

@Repository
public class AuditLogRepository {

    private final AuditLogJpaRepository rows;

    AuditLogRepository(AuditLogJpaRepository rows) {
        this.rows = rows;
    }

    /** Joins the current transaction, or saves the entry on its own when there is none. */
    public void add(AuditEntry entry) {
        rows.save(new AuditEntity(entry));
    }
}
