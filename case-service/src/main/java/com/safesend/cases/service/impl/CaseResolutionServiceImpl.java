package com.safesend.cases.service.impl;

import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.CaseNote;
import com.safesend.cases.domain.CaseRefused;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.domain.Summary;
import com.safesend.cases.dto.CaseResponse;
import com.safesend.cases.dto.ResolveRequest;
import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.enums.Resolution;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.CaseNoteRepository;
import com.safesend.cases.repository.CaseRepository;
import com.safesend.cases.repository.OutboxRepository;
import com.safesend.cases.repository.SummaryRepository;
import com.safesend.cases.service.CaseResolutionService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
class CaseResolutionServiceImpl implements CaseResolutionService {

    private static final String ACTION = "RESOLVE_CASE";
    private static final String CASE = "CASE";
    private static final Logger log = LoggerFactory.getLogger(CaseResolutionServiceImpl.class);

    private record Result(ReviewCase resolved, AuditOutcome outcome, Optional<Summary> summary) { }

    private final TransactionOperations transaction;
    private final CaseRepository cases;
    private final CaseNoteRepository notes;
    private final SummaryRepository summaries;
    private final OutboxRepository outbox;
    private final AuditLogRepository auditLog;

    CaseResolutionServiceImpl(TransactionOperations transaction, CaseRepository cases, CaseNoteRepository notes,
            SummaryRepository summaries, OutboxRepository outbox, AuditLogRepository auditLog) {
        this.transaction = transaction;
        this.cases = cases;
        this.notes = notes;
        this.summaries = summaries;
        this.outbox = outbox;
        this.auditLog = auditLog;
    }

    /** Not @Transactional: a refusal is recorded after the rollback, so that its audit entry survives. */
    @Override
    public CaseResponse resolve(UUID analystId, UUID id, ResolveRequest request) {
        CaseNote note = CaseNote.write(request.note());
        try {
            Result result = transaction.execute(status -> resolveOnce(analystId, id, request.resolution(), note));
            // Only now is it committed. Logged earlier, a failed commit would leave a line for no decision.
            log.info("Case {} {}, correlation {}", id, result.outcome(), result.resolved().correlationId());
            return CaseResponse.of(result.resolved(), Optional.of(note), result.summary());
        } catch (CaseRefused refused) {
            recordRefusal(analystId, id, refused);
            throw refused;
        }
    }

    /** The lock comes first. A second analyst waits here, and then sees the decision of the first. */
    private Result resolveOnce(UUID analystId, UUID id, Resolution resolution, CaseNote note) {
        ReviewCase found = cases.lock(id)
                .orElseThrow(() -> new CaseRefused(RefusalReason.CASE_NOT_FOUND, UUID.randomUUID()));
        if (!found.isOpen()) {
            return replay(analystId, found, resolution, note);
        }
        // PostgreSQL keeps microseconds. Dropping the rest makes a replay answer exactly the same.
        ReviewCase resolved = found.resolve(resolution, analystId, Instant.now().truncatedTo(ChronoUnit.MICROS));
        cases.saveDecision(resolved);
        notes.add(resolved, note);
        outbox.addCaseResolved(resolved, resolution);
        return record(analystId, resolved, outcomeOf(resolution));
    }

    private Result replay(UUID analystId, ReviewCase found, Resolution resolution, CaseNote note) {
        boolean sameRequest = found.wasResolvedBy(analystId, resolution)
                && notes.find(found.id()).filter(note::equals).isPresent();
        if (!sameRequest) {
            throw new CaseRefused(RefusalReason.ALREADY_RESOLVED, found.correlationId());
        }
        return record(analystId, found, AuditOutcome.REPLAYED);
    }

    private Result record(UUID analystId, ReviewCase resolved, AuditOutcome outcome) {
        auditLog.add(new AuditEntry(Instant.now(), analystId.toString(), ACTION, CASE, resolved.id(), outcome,
                Optional.empty(), resolved.correlationId()));
        return new Result(resolved, outcome, summaries.find(resolved.id()));
    }

    /** If the entry cannot be saved, the caller gets an error and not the refusal, so no refusal goes missing unnoticed. */
    private void recordRefusal(UUID analystId, UUID id, CaseRefused refused) {
        log.info("Decision about case {} REFUSED, {}, correlation {}", id, refused.reason(), refused.correlationId());
        auditLog.add(AuditEntry.refused(analystId, ACTION, CASE, id, refused.reason(), refused.correlationId()));
    }

    private static AuditOutcome outcomeOf(Resolution resolution) {
        return switch (resolution) {
            case APPROVE -> AuditOutcome.APPROVED;
            case REJECT -> AuditOutcome.REJECTED;
        };
    }
}
