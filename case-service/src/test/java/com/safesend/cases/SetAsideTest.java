package com.safesend.cases;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

/** Starts with an empty table of set-aside events, and nothing from Kafka arrives in between. */
public abstract class SetAsideTest extends CaseTest {

    protected static final String LIST = "/api/set-aside-events";

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    @BeforeEach
    void emptyTheTable() {
        listeners.getListenerContainer("set-aside-events").stop();
        db.sql("DELETE FROM set_aside_events").update();
    }

    @AfterEach
    void readAgain() {
        listeners.getListenerContainer("set-aside-events").start();
    }

    /** Saved by the wallet, this long ago. */
    protected UUID insertEvent(String topic, byte[] key, byte[] value, String ago) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO set_aside_events (id, service, original_topic, original_partition, original_offset, reason,
                    set_aside_at, correlation_id, message_key, value)
                VALUES (?, 'WALLET', ?, 3, ?, 'UNKNOWN_TRANSFER', now() - ?::interval, ?, ?::bytea, ?::bytea)""")
                .params(id, topic, ThreadLocalRandom.current().nextLong(1L << 60), ago, UUID.randomUUID(), key, value)
                .update();
        return id;
    }

    protected HttpResponse<String> replay(UUID id) {
        return replay(id.toString(), analystToken());
    }

    protected HttpResponse<String> replay(String id, String token) {
        return send(as(token, uri(LIST + "/" + id + "/replay")).POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    protected String statusOf(UUID id) {
        return json(get(LIST)).get("events").valueStream().filter(event -> event.get("id").asString().equals(id.toString()))
                .map(event -> event.get("status").asString()).findFirst().orElse("GONE");
    }
}
