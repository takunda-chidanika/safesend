package com.safesend.wallet.domain;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Where Kafka keeps an event. This names it even when nothing inside it can be read. */
public record EventPosition(String topic, int partition, long offset) {

    /** Always the same for the same position. */
    public UUID id() {
        return UUID.nameUUIDFromBytes(toString().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        return topic + "/" + partition + "/" + offset;
    }
}
