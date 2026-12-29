package com.safesend.cases;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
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
