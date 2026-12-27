package com.safesend.cases.repository;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.entity.CaseEntity;
import com.safesend.cases.enums.CaseStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CaseRepository {

    private final CaseJpaRepository rows;

    CaseRepository(CaseJpaRepository rows) {
        this.rows = rows;
    }

    /** Returns false, and changes nothing, if this transfer already has a case. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean addIfFirst(ReviewCase opened) {
        HeldPayment payment = opened.payment();
        return rows.insertIfAbsent(opened.id(), payment.transferId(), payment.senderAccountId(),
                payment.recipientAccountId(), payment.amount().amount(), Money.CURRENCY, payment.score().orElse(null),
                payment.reasons().toArray(String[]::new), payment.decidedBy().name(), opened.correlationId(),
                opened.status().name(), opened.heldSince(), opened.openedAt()) == 1;
    }

    public Optional<ReviewCase> find(UUID id) {
        return rows.findById(id).map(CaseEntity::toDomain);
    }

    /** The lock lasts until the caller's transaction ends, so it refuses to run without one. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ReviewCase> lock(UUID id) {
        return rows.lockById(id).map(CaseEntity::toDomain);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void saveDecision(ReviewCase resolved) {
        rows.findById(resolved.id()).orElseThrow().resolve(resolved.status(), resolved.decision().orElseThrow());
    }

    public Optional<ReviewCase> findByTransfer(UUID transferId) {
        return rows.findByTransferId(transferId).map(CaseEntity::toDomain);
    }

    public List<ReviewCase> findLongestHeld(CaseStatus status, int limit) {
        return rows.findByStatusOrderByHeldSinceAscIdAsc(status, Limit.of(limit)).stream()
                .map(CaseEntity::toDomain).toList();
    }
}
