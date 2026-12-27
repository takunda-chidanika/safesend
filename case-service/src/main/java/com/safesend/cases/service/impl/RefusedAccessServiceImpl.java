package com.safesend.cases.service.impl;

import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.service.RefusedAccessService;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class RefusedAccessServiceImpl implements RefusedAccessService {

    private final AuditLogRepository auditLog;

    RefusedAccessServiceImpl(AuditLogRepository auditLog) {
        this.auditLog = auditLog;
    }

    @Override
    public void record(UUID userId, String action, RefusalReason reason) {
        auditLog.add(AuditEntry.refused(userId, action, "USER", userId, reason, UUID.randomUUID()));
    }
}
