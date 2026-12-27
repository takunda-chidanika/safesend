package com.safesend.cases.repository;

import com.safesend.cases.domain.CaseDecision;
import com.safesend.cases.domain.CaseNote;
import com.safesend.cases.domain.ReviewCase;
import com.safesend.cases.entity.CaseNoteEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The only way to a note, so that it cannot slip into the list, an event or the audit log. */
@Repository
public class CaseNoteRepository {

    private final CaseNoteJpaRepository rows;

    CaseNoteRepository(CaseNoteJpaRepository rows) {
        this.rows = rows;
    }

    public Optional<CaseNote> find(UUID caseId) {
        return rows.findById(caseId).map(CaseNoteEntity::toDomain);
    }

    /** Its author and time are those of the decision, and the database checks that. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(ReviewCase resolved, CaseNote note) {
        CaseDecision decision = resolved.decision().orElseThrow();
        rows.save(new CaseNoteEntity(resolved.id(), decision.analystId(), decision.decidedAt(), note));
    }
}
