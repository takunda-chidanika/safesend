package com.safesend.cases.repository;

import com.safesend.cases.entity.CaseEntity;
import com.safesend.cases.enums.CaseStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface CaseJpaRepository extends Repository<CaseEntity, UUID> {

    /**
     * Waits for another transaction that is adding the same transfer, then adds nothing. Only that rule is named, so any
     * other broken rule is still an error.
     */
    @Modifying
    @Query(value = """
            INSERT INTO cases (id, transfer_id, sender_account_id, recipient_account_id, amount, currency, score, reasons,
                decided_by, correlation_id, status, held_since, opened_at)
            VALUES (:id, :transferId, :senderAccountId, :recipientAccountId, :amount, :currency, :score, :reasons,
                :decidedBy, :correlationId, :status, :heldSince, :openedAt)
            ON CONFLICT (transfer_id) DO NOTHING""", nativeQuery = true)
    int insertIfAbsent(UUID id, UUID transferId, UUID senderAccountId, UUID recipientAccountId, BigDecimal amount,
            String currency, Integer score, String[] reasons, String decidedBy, UUID correlationId, String status,
            Instant heldSince, Instant openedAt);

    Optional<CaseEntity> findById(UUID id);

    /** Waits for another transaction that is deciding about this case, and then sees what it decided. */
    @Query(value = "SELECT * FROM cases WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<CaseEntity> lockById(UUID id);

    Optional<CaseEntity> findByTransferId(UUID transferId);

    List<CaseEntity> findByStatusOrderByHeldSinceAscIdAsc(CaseStatus status, Limit limit);
}
