package com.safesend.cases.domain;

import com.safesend.cases.enums.EventReader;
import com.safesend.cases.enums.ReplayStatus;
import com.safesend.cases.enums.WrongEventReason;
import java.time.Instant;
import java.util.UUID;

/** An event that a service could not use, without its content. */
public record SetAsideEvent(UUID id, EventReader service, EventPosition position, WrongEventReason reason,
        Instant setAsideAt, UUID correlationId, ReplayStatus status) { }
