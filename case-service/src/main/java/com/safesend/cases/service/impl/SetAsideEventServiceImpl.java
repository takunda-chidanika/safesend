package com.safesend.cases.service.impl;

import com.safesend.cases.domain.AuditEntry;
import com.safesend.cases.domain.Replay;
import com.safesend.cases.domain.SetAsideCopy;
import com.safesend.cases.domain.SetAsideEvent;
import com.safesend.cases.dto.SetAsideEventResponse;
import com.safesend.cases.dto.SetAsideListResponse;
import com.safesend.cases.enums.AuditOutcome;
import com.safesend.cases.enums.RefusalReason;
import com.safesend.cases.enums.ReplayStatus;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.SetAsideEventRepository;
import com.safesend.cases.service.SetAsideEventService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
class SetAsideEventServiceImpl implements SetAsideEventService {

    private static final int MOST_SHOWN = 50;
    /** They may be kept for 30 days. The day between leaves time for more tries, as for the summaries. */
    private static final Duration KEPT_FOR = Duration.ofDays(29);
    private static final String ACTION = "REPLAY_EVENT";
    private static final String ENTITY = "SET_ASIDE_EVENT";
    private static final Logger log = LoggerFactory.getLogger(SetAsideEventServiceImpl.class);

    private final TransactionOperations transaction;
    private final SetAsideEventRepository events;
    private final AuditLogRepository auditLog;
    private final Clock clock;

    SetAsideEventServiceImpl(TransactionOperations transaction, SetAsideEventRepository events,
            AuditLogRepository auditLog, Clock clock) {
        this.transaction = transaction;
        this.events = events;
        this.auditLog = auditLog;
        this.clock = clock;
    }

    /** A time in the future counts as now. Otherwise a wrong clock could keep an event for too long. */
    @Override
    public void save(SetAsideCopy copy) {
        Instant now = clock.instant();
        events.addIfFirst(copy, copy.setAsideAt().isAfter(now) ? now : copy.setAsideAt());
    }

    @Override
    public SetAsideListResponse list() {
        return SetAsideListResponse.of(events.findOpenFirst(MOST_SHOWN + 1), MOST_SHOWN, events.countOpen());
    }

    @Override
    public Optional<SetAsideEventResponse> requestReplay(UUID analystId, UUID id) {
        return transaction.execute(status -> requestOnce(analystId, id)).map(SetAsideEventResponse::of);
    }

    /** The lock comes first. A second click waits here, and then sees the first one. */
    private Optional<SetAsideEvent> requestOnce(UUID analystId, UUID id) {
        Optional<SetAsideEvent> found = events.lock(id);
        if (found.isEmpty()) {
            auditLog.add(AuditEntry.refused(analystId, ACTION, ENTITY, id, RefusalReason.EVENT_NOT_FOUND,
                    UUID.randomUUID()));
            return found;
        }
        boolean first = found.get().status() == ReplayStatus.OPEN;
        auditLog.add(new AuditEntry(clock.instant(), analystId.toString(), ACTION, ENTITY, id,
                first ? AuditOutcome.REQUESTED : AuditOutcome.REPLAYED, Optional.empty(), found.get().correlationId()));
        return first ? Optional.of(events.requestReplay(id, clock.instant())) : found;
    }

    @Override
    public List<UUID> requestedReplays() {
        return events.findRequested();
    }

    @Override
    public Optional<Replay> findReplay(UUID id) {
        return events.findReplay(id);
    }

    @Override
    public void markSent(UUID id) {
        events.markSent(id, clock.instant());
    }

    @Override
    @Scheduled(initialDelayString = "1m", fixedDelayString = "1h")
    public void deleteExpired() {
        try {
            int deleted = events.deleteSetAsideUntil(clock.instant().minus(KEPT_FOR));
            if (deleted > 0) {
                log.info("Deleted {} set-aside events from 29 days ago or earlier", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Old set-aside events could not be deleted and will be tried again in an hour, {}",
                    e.getClass().getSimpleName());
        }
    }
}
