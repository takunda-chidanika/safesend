package com.safesend.cases.entity;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.domain.SetAsideEvent;
import com.safesend.cases.enums.EventReader;
import com.safesend.cases.enums.ReplayStatus;
import com.safesend.cases.enums.WrongEventReason;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Without the key and the value, so that a list can neither load nor show them. SetAsideEventJpaRepository has both. */
@Entity
@Table(name = "set_aside_events")
public class SetAsideEventEntity {

    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    private EventReader service;
    private String originalTopic;
    private int originalPartition;
    private long originalOffset;
    @Enumerated(EnumType.STRING)
    private WrongEventReason reason;
    private Instant setAsideAt;
    private UUID correlationId;
    private Instant requestedAt;
    private Instant sentAt;

    protected SetAsideEventEntity() { }

    public void request(Instant now) {
        requestedAt = now;
    }

    public SetAsideEvent toDomain() {
        return new SetAsideEvent(id, service, new EventPosition(originalTopic, originalPartition, originalOffset),
                reason, setAsideAt, correlationId, status());
    }

    private ReplayStatus status() {
        if (requestedAt == null) {
            return ReplayStatus.OPEN;
        }
        return sentAt == null ? ReplayStatus.SENDING : ReplayStatus.SENT;
    }
}
