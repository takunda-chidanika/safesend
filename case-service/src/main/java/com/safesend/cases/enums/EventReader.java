package com.safesend.cases.enums;

import java.util.Set;

/** The services that read events, with the topics that each one reads. It can have set aside nothing else. */
public enum EventReader {
    WALLET("transfer.scored", "case.resolved"),
    CASES("transfer.scored"),
    FRAUD("transfer.requested");

    private final Set<String> topics;

    EventReader(String... topics) {
        this.topics = Set.of(topics);
    }

    public boolean reads(String topic) {
        return topics.contains(topic);
    }
}
