package com.safesend.cases.domain;

import com.safesend.cases.enums.EventReader;
import com.safesend.cases.enums.WrongEventReason;
import java.time.Instant;
import java.util.UUID;

/** An event as its service set it aside. The key and the value are null if the event has none. */
public record SetAsideCopy(EventReader service, EventPosition position, WrongEventReason reason, Instant setAsideAt,
        UUID correlationId, byte[] key, byte[] value) { }
