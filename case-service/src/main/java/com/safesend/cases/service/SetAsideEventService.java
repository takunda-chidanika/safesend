package com.safesend.cases.service;

import com.safesend.cases.domain.Replay;
import com.safesend.cases.domain.SetAsideCopy;
import com.safesend.cases.dto.SetAsideEventResponse;
import com.safesend.cases.dto.SetAsideListResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The events that a service could not use. An analyst can have one sent again, after its cause was repaired. */
public interface SetAsideEventService {

    /** Saves the event once, however often it is called. */
    void save(SetAsideCopy copy);

    /** The open ones first and then the newest, at most 50. */
    SetAsideListResponse list();

    /**
     * Only the first request counts. A later one gets the current state. Each is recorded in the audit log, with the
     * analyst as actor, also if the event is unknown and the answer is empty.
     */
    Optional<SetAsideEventResponse> requestReplay(UUID analystId, UUID id);

    /** What was requested and is not sent yet, the oldest request first. */
    List<UUID> requestedReplays();

    /** Empty if the event was sent or deleted in the meantime. */
    Optional<Replay> findReplay(UUID id);

    void markSent(UUID id);

    /** Deletes what was set aside 29 days ago or earlier. A failure is logged and tried again later. */
    void deleteExpired();
}
