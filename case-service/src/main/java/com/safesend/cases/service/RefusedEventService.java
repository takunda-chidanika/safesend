package com.safesend.cases.service;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.enums.WrongEventReason;
import java.util.UUID;

public interface RefusedEventService {

    /** Adds to the audit log that this event is wrong. Once for each position, however often it is called. */
    void record(EventPosition position, WrongEventReason reason, UUID correlationId);
}
