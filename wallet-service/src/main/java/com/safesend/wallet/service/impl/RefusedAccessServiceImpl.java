package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.AuditEntry;
import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.service.RefusedAccessService;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class RefusedAccessServiceImpl implements RefusedAccessService {

    private final AuditLogRepository auditLog;

    RefusedAccessServiceImpl(AuditLogRepository auditLog) {
        this.auditLog = auditLog;
    }

    @Override
    public void recordWrongRole(UUID userId, String action) {
        auditLog.add(AuditEntry.refused(userId, action, "USER", userId, RefusalReason.WRONG_ROLE, UUID.randomUUID()));
    }
}
