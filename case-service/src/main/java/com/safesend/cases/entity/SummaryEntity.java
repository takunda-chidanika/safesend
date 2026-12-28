package com.safesend.cases.entity;

import com.safesend.cases.domain.Summary;
import com.safesend.cases.domain.SummaryReason;
import com.safesend.cases.enums.WrittenBy;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/** Only for reading. A new one is saved by an INSERT that can meet an existing one, see SummaryJpaRepository. */
@Entity
@Table(name = "case_summaries")
public class SummaryEntity {

    @Id
    private UUID caseId;
    @Enumerated(EnumType.STRING)
    private WrittenBy writtenBy;
    private String whatHappened;
    private String[] reasonCodes;
    private String[] explanations;
    private String[] whatToCheck;
    private Instant createdAt;

    protected SummaryEntity() { }

    public Summary toDomain() {
        List<SummaryReason> reasons = IntStream.range(0, reasonCodes.length)
                .mapToObj(i -> new SummaryReason(reasonCodes[i], explanations[i])).toList();
        return new Summary(writtenBy, whatHappened, reasons, List.of(whatToCheck), createdAt);
    }
}
