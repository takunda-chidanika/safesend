package com.safesend.cases.repository;

import com.safesend.cases.entity.CaseNoteEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

interface CaseNoteJpaRepository extends Repository<CaseNoteEntity, UUID> {

    Optional<CaseNoteEntity> findById(UUID caseId);

    void save(CaseNoteEntity note);
}
