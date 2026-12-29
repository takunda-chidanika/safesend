package com.safesend.cases.repository;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.domain.Replay;
import com.safesend.cases.domain.SetAsideCopy;
import com.safesend.cases.domain.SetAsideEvent;
import com.safesend.cases.entity.SetAsideEventEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SetAsideEventRepository {

    private final SetAsideEventJpaRepository rows;

    SetAsideEventRepository(SetAsideEventJpaRepository rows) {
        this.rows = rows;
    }

    /** Does nothing if the same event, from the same service and position, is already there. */
    public void addIfFirst(SetAsideCopy copy, Instant setAsideAt) {
        EventPosition position = copy.position();
        rows.insertIfAbsent(UUID.randomUUID(), copy.service().name(), position.topic(), position.partition(),
                position.offset(), copy.reason().name(), setAsideAt, copy.correlationId(), copy.key(), copy.value());
    }

    /** The open ones first, and then the newest. */
    public List<SetAsideEvent> findOpenFirst(int limit) {
        return rows.findOpenFirst(Limit.of(limit)).stream().map(SetAsideEventEntity::toDomain).toList();
    }

    public long countOpen() {
        return rows.countByRequestedAtIsNull();
    }

    /** The lock lasts until the caller's transaction ends, so it refuses to run without one. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<SetAsideEvent> lock(UUID id) {
        return rows.lockById(id).map(SetAsideEventEntity::toDomain);
    }

    /** Returns the event as it is now. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SetAsideEvent requestReplay(UUID id, Instant now) {
        SetAsideEventEntity row = rows.lockById(id).orElseThrow();
        row.request(now);
        return row.toDomain();
    }

    /** What an analyst asked for and Kafka has not confirmed, the oldest click first. */
    public List<UUID> findRequested() {
        return rows.findRequested();
    }

    public Optional<Replay> findReplay(UUID id) {
        return rows.findContent(id).map(row -> new Replay(
                new EventPosition(row.getTopic(), row.getPartition(), row.getOffset()), row.getKey(), row.getValue()));
    }

    public void markSent(UUID id, Instant now) {
        rows.markSent(id, now);
    }

    /** Returns how many were deleted. */
    public int deleteSetAsideUntil(Instant time) {
        return rows.deleteSetAsideUntil(time);
    }
}
