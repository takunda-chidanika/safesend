package com.safesend.cases.domain;

/** What to send again, and where it was before. The key and the value are null if the event has none. */
public record Replay(EventPosition position, byte[] key, byte[] value) { }
