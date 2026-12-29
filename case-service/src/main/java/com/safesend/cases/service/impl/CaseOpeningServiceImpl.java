package com.safesend.cases.service.impl;

import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.domain.WrongEvent;
import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.CaseRepository;
import com.safesend.cases.repository.OutboxRepository;
import com.safesend.cases.repository.ProcessedEventRepository;
import com.safesend.cases.service.CaseOpeningService;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Exceptions name no IDs or amounts, because they end up in the technical log. */
@Service
class CaseOpeningServiceImpl implements CaseOpeningService {

    private static final String FRAUD = "fraud-service";
    private static final String THIS_SERVICE = "case-service";
    private static final String OPEN = "OPEN_CASE";
    private static final String RESEND = "RESEND_DECISION";
    private static final Logger log = LoggerFactory.getLogger(CaseOpeningServiceImpl.class);

    private final TransactionOperations transaction;
    private final CaseRepository cases;
    private final ProcessedEventRepository processedEvents;
    private final OutboxRepository outbox;
    private final AuditLogRepository auditLog;
    private final Duration resendAfter;

    CaseOpeningServiceImpl(TransactionOperations transaction, CaseRepository cases,
            ProcessedEventRepository processedEvents, OutboxRepository outbox, AuditLogRepository auditLog,
            @Value("${cases.resend-decision-after}") Duration resendAfter) {
        this.transaction = transaction;
        this.cases = cases;
        this.processedEvents = processedEvents;
        this.outbox = outbox;
        this.auditLog = auditLog;
        this.resendAfter = resendAfter;
    }

    @Override
    public void open(ReviewRequest request) {
        AuditOutcome outcome = transaction.execute(status -> openOnce(request));
        // Only now is it committed. Logged earlier, a failed commit would leave a line for a case that does not exist.
        log.info("Case for transfer {} {}, correlation {}", request.payment().transferId(), outcome,
                request.correlationId());
    }

    /** Everyone saves the event first and the case second, so two transactions never wait for each other. */
    private AuditOutcome openOnce(ReviewRequest request) {
        UUID transferId = request.payment().transferId();
        if (!processedEvents.remember(request.eventId(), transferId).equals(transferId)) {
            throw new WrongEvent(WrongEventReason.EVENT_ID_REUSED, "The event ID was already used for another transfer");
        }
        ReviewCase opened = ReviewCase.open(request, Instant.now());
        boolean first = cases.addIfFirst(opened);
        ReviewCase kept = first ? opened : existingCase(request.payment());
        AuditOutcome outcome = first ? AuditOutcome.OPENED : AuditOutcome.REPLAYED;
        record(FRAUD, OPEN, kept, outcome, request.correlationId());
        return resendLostDecision(kept) ? AuditOutcome.RESENT : outcome;
    }

    /**
     * Fraud repeats its event when the wallet asks about a payment that still waits. If its decision left long ago, it
     * did not arrive. A decision that is still in the outbox is not lost.
     */
    private boolean resendLostDecision(ReviewCase kept) {
        if (kept.isOpen() || !outbox.resendCaseResolved(kept.id(), Instant.now().minus(resendAfter))) {
            return false;
        }
        record(THIS_SERVICE, RESEND, kept, AuditOutcome.RESENT, kept.correlationId());
        return true;
    }

    private void record(String actor, String action, ReviewCase about, AuditOutcome outcome, UUID correlationId) {
        auditLog.add(new AuditEntry(Instant.now(), actor, action, "CASE", about.id(), outcome, Optional.empty(),
                correlationId));
    }

    /** A case that is missing or cannot be read is this service's own fault, not the event's. So no WrongEvent then. */
    private ReviewCase existingCase(HeldPayment payment) {
        ReviewCase existing = cases.findByTransfer(payment.transferId())
                .orElseThrow(() -> new IllegalStateException("The transfer has a case that cannot be found"));
        if (!existing.payment().hasSameDetailsAs(payment)) {
            throw new WrongEvent(WrongEventReason.DETAILS_DO_NOT_MATCH,
                    "The transfer already has a case with other details");
        }
        return existing;
    }
}
