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
import com.safesend.cases.repository.ProcessedEventRepository;
import com.safesend.cases.service.CaseOpeningService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Exceptions name no IDs or amounts, because they end up in the technical log. */
@Service
class CaseOpeningServiceImpl implements CaseOpeningService {

    private static final String ACTOR = "fraud-service";
    private static final String ACTION = "OPEN_CASE";
    private static final Logger log = LoggerFactory.getLogger(CaseOpeningServiceImpl.class);

    private final TransactionOperations transaction;
    private final CaseRepository cases;
    private final ProcessedEventRepository processedEvents;
    private final AuditLogRepository auditLog;

    CaseOpeningServiceImpl(TransactionOperations transaction, CaseRepository cases,
            ProcessedEventRepository processedEvents, AuditLogRepository auditLog) {
        this.transaction = transaction;
        this.cases = cases;
        this.processedEvents = processedEvents;
        this.auditLog = auditLog;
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
        UUID caseId = first ? opened.id() : existingCase(request.payment()).id();
        AuditOutcome outcome = first ? AuditOutcome.OPENED : AuditOutcome.REPLAYED;
        auditLog.add(new AuditEntry(Instant.now(), ACTOR, ACTION, "CASE", caseId, outcome, Optional.empty(),
                request.correlationId()));
        return outcome;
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
