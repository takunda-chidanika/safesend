package com.safesend.cases.entity;

import com.safesend.cases.domain.CaseNote;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "case_notes")
public class CaseNoteEntity {

    @Id
    private UUID caseId;
    private UUID author;
    private Instant createdAt;
    private String text;

    protected CaseNoteEntity() { }

    public CaseNoteEntity(UUID caseId, UUID author, Instant createdAt, CaseNote note) {
        this.caseId = caseId;
        this.author = author;
        this.createdAt = createdAt;
        this.text = note.text();
    }

    /** As it is. The rules for new notes may have changed since it was written. */
    public CaseNote toDomain() {
        return new CaseNote(text);
    }
}
