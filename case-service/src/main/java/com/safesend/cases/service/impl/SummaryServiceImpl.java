package com.safesend.cases.service.impl;

import com.safesend.cases.client.FraudSummaryClient;
import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.CaseWithoutSummary;
import com.safesend.cases.domain.NoSummary;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.domain.Summary;
import com.safesend.cases.domain.SummaryRetries;
import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.CaseRepository;
import com.safesend.cases.repository.SummaryRepository;
import com.safesend.cases.service.SummaryService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
class SummaryServiceImpl implements SummaryService {

    /**
     * The privacy notice promises up to 30 days. With 30 here, a summary would stay longer whenever the job is late or
     * fails. The day between leaves time for many more tries. This is the age of the case, which is never younger than
     * its summary. The same limit decides which cases are asked for, so a deleted summary is never asked for again.
     * Fraud also uses 29 days.
     */
    private static final Duration KEPT_FOR = Duration.ofDays(29);
    private static final String ACTOR = "case-service";
    private static final String ACTION = "ADD_SUMMARY";
    private static final Logger log = LoggerFactory.getLogger(SummaryServiceImpl.class);

    private final TransactionOperations transaction;
    private final FraudSummaryClient fraud;
    private final CaseRepository cases;
    private final SummaryRepository summaries;
    private final AuditLogRepository auditLog;
    private final Clock clock;
    private final SummaryRetries retries = new SummaryRetries();

    SummaryServiceImpl(TransactionOperations transaction, FraudSummaryClient fraud, CaseRepository cases,
            SummaryRepository summaries, AuditLogRepository auditLog, Clock clock) {
        this.transaction = transaction;
        this.fraud = fraud;
        this.cases = cases;
        this.summaries = summaries;
        this.auditLog = auditLog;
        this.clock = clock;
    }

    @Override
    @Scheduled(scheduler = "summaryThread", initialDelayString = "${cases.summaries.delay}",
            fixedDelayString = "${cases.summaries.delay}")
    public void addMissing() {
        try {
            Optional<CaseWithoutSummary> next = next();
            while (next.isPresent()) {
                addTo(next.get());
                next = stopping() ? Optional.empty() : next();
            }
        } catch (RuntimeException e) {
            log.warn("The open cases without a summary cannot be read and will be looked for again, {}", nameOf(e));
        }
    }

    /** Every hour, so that a run that failed is soon repeated. Usually there is nothing to delete, and then no line. */
    @Override
    @Scheduled(initialDelayString = "1m", fixedDelayString = "1h")
    public void deleteExpired() {
        try {
            int deleted = summaries.deleteOfCasesOpenedUntil(expired());
            if (deleted > 0) {
                log.info("Deleted {} summaries of cases that were opened 29 days ago or earlier", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Old summaries could not be deleted and will be tried again in an hour, {}", nameOf(e));
        }
    }

    /** Cases that never failed come first. Otherwise a few old ones that always fail slowly could use up all the time. */
    private Optional<CaseWithoutSummary> next() {
        return summaries.findCaseWithoutSummary(expired(), retries.caseIds()).or(this::nextRetry);
    }

    private Optional<CaseWithoutSummary> nextRetry() {
        for (var due = retries.nextDue(clock.instant()); due.isPresent(); due = retries.nextDue(clock.instant())) {
            var found = summaries.findCaseWithoutSummary(expired(), due.get());
            if (found.isPresent()) {
                return found;
            }
            retries.forget(due.get());
        }
        return Optional.empty();
    }

    /** Fraud is asked before the transaction begins. Otherwise a slow answer would hold a connection and a lock. */
    private void addTo(CaseWithoutSummary open) {
        try {
            Summary summary = fraud.summaryOf(open.transferId());
            boolean added = Boolean.TRUE.equals(transaction.execute(status -> addOnce(open.caseId(), summary)));
            retries.forget(open.caseId());
            // Only now is it committed. Logged earlier, a failed commit would leave a line for no summary.
            log.info("Summary for case {} {}", open.caseId(), added ? "ADDED" : "no longer needed");
        } catch (RuntimeException e) {
            if (!stopping()) {
                Duration wait = retries.failed(open.caseId(), clock.instant());
                log.warn("No summary for case {} yet, {}. Next try in {} seconds", open.caseId(),
                        e instanceof NoSummary ? e.getMessage() : nameOf(e), wait.toSeconds());
            }
        }
    }

    /**
     * With the lock that a decision also takes. A summary that arrives after the decision is dropped, so a decided case
     * never shows a text that the analyst could not have seen.
     */
    private boolean addOnce(UUID caseId, Summary summary) {
        Optional<ReviewCase> open = cases.lock(caseId).filter(ReviewCase::isOpen);
        if (open.isEmpty() || !summaries.addIfFirst(caseId, summary)) {
            return false;
        }
        auditLog.add(new AuditEntry(clock.instant(), ACTOR, ACTION, "CASE", caseId, AuditOutcome.ADDED,
                Optional.empty(), open.get().correlationId()));
        return true;
    }

    private Instant expired() {
        return clock.instant().minus(KEPT_FOR);
    }

    /** The service is shutting down and has interrupted this thread. */
    private static boolean stopping() {
        return Thread.currentThread().isInterrupted();
    }

    /** Without the message, which could repeat something of the summary. */
    private static String nameOf(RuntimeException error) {
        return error.getClass().getSimpleName();
    }
}
