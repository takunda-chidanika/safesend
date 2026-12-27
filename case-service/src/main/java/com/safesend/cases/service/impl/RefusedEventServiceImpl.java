package com.safesend.cases.service.impl;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.service.RefusedEventService;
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
