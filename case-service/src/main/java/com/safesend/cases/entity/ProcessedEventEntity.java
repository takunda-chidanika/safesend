package com.safesend.cases.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "processed_events")
public class ProcessedEventEntity {

    @Id
    private UUID eventId;
    private UUID transferId;
    private Instant processedAt;

    protected ProcessedEventEntity() { }

    public UUID getTransferId() {
        return transferId;
    }
}
