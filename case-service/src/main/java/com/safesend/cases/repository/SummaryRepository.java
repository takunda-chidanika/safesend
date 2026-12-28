package com.safesend.cases.repository;

import com.safesend.cases.domain.CaseWithoutSummary;
import com.safesend.cases.domain.Summary;
import com.safesend.cases.domain.SummaryReason;
import com.safesend.cases.entity.SummaryEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SummaryRepository {

    private final SummaryJpaRepository rows;

    SummaryRepository(SummaryJpaRepository rows) {
        this.rows = rows;
    }

    public Optional<Summary> find(UUID caseId) {
        return rows.findById(caseId).map(SummaryEntity::toDomain);
    }

    /** The open case that has been held for the longest time, without the skipped ones. */
    public Optional<CaseWithoutSummary> findCaseWithoutSummary(Instant openedAfter, Set<UUID> skipped) {
        return rows.findLongestHeldWithoutSummary(openedAfter, skipped);
    }

    /** Empty if this case no longer needs one. */
    public Optional<CaseWithoutSummary> findCaseWithoutSummary(Instant openedAfter, UUID caseId) {
        return rows.findWithoutSummary(caseId, openedAfter);
    }

    /** Returns false, and changes nothing, if the case already has a summary. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean addIfFirst(UUID caseId, Summary summary) {
        return rows.insertIfAbsent(caseId, summary.writtenBy().name(), summary.whatHappened(),
                summary.reasons().stream().map(SummaryReason::code).toArray(String[]::new),
                summary.reasons().stream().map(SummaryReason::explanation).toArray(String[]::new),
                summary.whatToCheck().toArray(String[]::new), summary.createdAt()) == 1;
    }

    /** Returns how many were deleted. */
    public int deleteOfCasesOpenedUntil(Instant time) {
        return rows.deleteOfCasesOpenedUntil(time);
    }
}
