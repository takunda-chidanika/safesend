package com.safesend.cases.service.impl;

import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.CaseNote;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.domain.Summary;
import com.safesend.cases.dto.CaseListResponse;
import com.safesend.cases.dto.CaseResponse;
import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.enums.CaseStatus;
import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.CaseNoteRepository;
import com.safesend.cases.repository.CaseRepository;
import com.safesend.cases.repository.SummaryRepository;
import com.safesend.cases.service.CaseService;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class CaseServiceImpl implements CaseService {

    private static final int MOST_SHOWN = 100;
    private static final String READ = "READ_CASE";
    private static final String CASE = "CASE";

    private final CaseRepository cases;
    private final CaseNoteRepository notes;
    private final SummaryRepository summaries;
    private final AuditLogRepository auditLog;

    CaseServiceImpl(CaseRepository cases, CaseNoteRepository notes, SummaryRepository summaries,
            AuditLogRepository auditLog) {
        this.cases = cases;
        this.notes = notes;
        this.summaries = summaries;
        this.auditLog = auditLog;
    }

    @Override
    public CaseListResponse listOpen() {
        return CaseListResponse.of(cases.findLongestHeld(CaseStatus.OPEN, MOST_SHOWN + 1), MOST_SHOWN);
    }

    /** Has no transaction around it, so the entry is committed before the case leaves this method. */
    @Override
    public Optional<CaseResponse> read(UUID analystId, UUID id) {
        Optional<ReviewCase> found = cases.find(id);
        // An open case has no note. Asking anyway could show one that was saved since the line above.
        Optional<CaseNote> note = found.flatMap(ReviewCase::decision).flatMap(decided -> notes.find(id));
        Optional<Summary> summary = found.flatMap(shown -> summaries.find(id));
        auditLog.add(found.map(shown -> allowed(analystId, shown)).orElseGet(() -> AuditEntry.refused(analystId, READ,
                CASE, id, RefusalReason.CASE_NOT_FOUND, UUID.randomUUID())));
        return found.map(shown -> CaseResponse.of(shown, note, summary));
    }

    /** With the payment's own correlation ID, so that everything about one payment can be found together. */
    private static AuditEntry allowed(UUID analystId, ReviewCase shown) {
        return new AuditEntry(Instant.now(), analystId.toString(), READ, CASE, shown.id(), AuditOutcome.ALLOWED,
                Optional.empty(), shown.correlationId());
    }
}
