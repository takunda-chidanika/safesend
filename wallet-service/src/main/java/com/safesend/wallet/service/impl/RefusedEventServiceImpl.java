package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.EventPosition;
import com.safesend.wallet.enums.WrongEventReason;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.service.RefusedEventService;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class RefusedEventServiceImpl implements RefusedEventService {

    private final AuditLogRepository auditLog;

    RefusedEventServiceImpl(AuditLogRepository auditLog) {
        this.auditLog = auditLog;
    }

    @Override
    public void record(EventPosition position, WrongEventReason reason, UUID correlationId) {
        auditLog.addRefusedEventOnce(position, reason, correlationId);
    }
}
