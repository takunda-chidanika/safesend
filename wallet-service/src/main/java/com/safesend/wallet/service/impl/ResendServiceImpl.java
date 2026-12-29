package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.AuditEntry;
import com.safesend.wallet.domain.ResendWaits;
import com.safesend.wallet.domain.ResentTransfer;
import com.safesend.wallet.enums.AuditOutcome;
import com.safesend.wallet.enums.TransferStatus;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.repository.WaitingTransferRepository;
import com.safesend.wallet.service.ResendService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Asks fraud again about payments that wait too long, because one of their events may be lost for good. */
@Service
class ResendServiceImpl implements ResendService {

    private static final int AT_MOST = 100;
    private static final int WARN_FROM = 3;
    private static final Logger log = LoggerFactory.getLogger(ResendServiceImpl.class);

    private final TransactionOperations transaction;
    private final WaitingTransferRepository waiting;
    private final AuditLogRepository auditLog;
    private final ResendWaits waits;

    ResendServiceImpl(TransactionOperations transaction, WaitingTransferRepository waiting, AuditLogRepository auditLog,
            @Value("${wallet.resend.pending-after}") Duration pending,
            @Value("${wallet.resend.in-review-after}") Duration inReview,
            @Value("${wallet.resend.again-after}") Duration again) {
        this.transaction = transaction;
        this.waiting = waiting;
        this.auditLog = auditLog;
        this.waits = new ResendWaits(pending, inReview, again);
    }

    @Override
    @Scheduled(initialDelayString = "${wallet.resend.delay}", fixedDelayString = "${wallet.resend.delay}")
    public void resendWaiting() {
        List<ResentTransfer> resent = transaction.execute(status -> markAndRecord());
        // Only now is it committed. A held payment may only wait for a person, so it gives no warning.
        resent.stream().filter(transfer -> transfer.status() == TransferStatus.PENDING
                && transfer.resends() >= WARN_FROM).forEach(transfer -> log.warn(
                        "Transfer {} still waits, although it was sent to fraud again several times", transfer.transferId()));
    }

    private List<ResentTransfer> markAndRecord() {
        List<ResentTransfer> resent = waiting.markUnsent(waits, AT_MOST);
        resent.forEach(transfer -> auditLog.add(new AuditEntry(Instant.now(), "wallet-service", "RESEND_TRANSFER",
                "TRANSFER", transfer.transferId(), AuditOutcome.RESENT, Optional.empty(), transfer.correlationId())));
        return resent;
    }
}
