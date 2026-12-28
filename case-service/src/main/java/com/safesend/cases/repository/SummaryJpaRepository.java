package com.safesend.cases.repository;

import com.safesend.cases.domain.CaseWithoutSummary;
import com.safesend.cases.entity.SummaryEntity;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

interface SummaryJpaRepository extends Repository<SummaryEntity, UUID> {

    String WITHOUT_SUMMARY = """
            SELECT new com.safesend.cases.domain.CaseWithoutSummary(c.id, c.transferId) FROM CaseEntity c
            WHERE c.status = OPEN AND c.openedAt > :openedAfter
                AND NOT EXISTS (SELECT 1 FROM SummaryEntity s WHERE s.caseId = c.id)
            """;

    Optional<SummaryEntity> findById(UUID caseId);

    @Query(WITHOUT_SUMMARY + "AND c.id NOT IN :skipped ORDER BY c.heldSince, c.id LIMIT 1")
    Optional<CaseWithoutSummary> findLongestHeldWithoutSummary(Instant openedAfter, Collection<UUID> skipped);

    @Query(WITHOUT_SUMMARY + "AND c.id = :id")
    Optional<CaseWithoutSummary> findWithoutSummary(UUID id, Instant openedAfter);

    @Modifying
    @Query(value = """
            INSERT INTO case_summaries (case_id, written_by, what_happened, reason_codes, explanations, what_to_check,
                created_at)
            VALUES (:caseId, :writtenBy, :whatHappened, :reasonCodes, :explanations, :whatToCheck, :createdAt)
            ON CONFLICT (case_id) DO NOTHING""", nativeQuery = true)
    int insertIfAbsent(UUID caseId, String writtenBy, String whatHappened, String[] reasonCodes, String[] explanations,
            String[] whatToCheck, Instant createdAt);

    @Transactional
    @Modifying
    @Query("""
            DELETE FROM SummaryEntity s
            WHERE s.caseId IN (SELECT c.id FROM CaseEntity c WHERE c.openedAt <= :openedUntil)""")
    int deleteOfCasesOpenedUntil(Instant openedUntil);
}
