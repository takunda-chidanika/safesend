package com.safesend.wallet.messaging;

import com.safesend.wallet.domain.Money;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads an event about one transfer strictly, the same way for every topic. The exceptions name the wrong field but
 * never its value, and have no cause, because Jackson and Java repeat the value.
 */
final class DecisionEvent {

    private final JsonNode event;
    private final JsonNode data;

    private DecisionEvent(JsonNode event) {
        this.event = event;
        this.data = event.path("data");
    }

    static DecisionEvent read(JsonMapper json, String type, String value) {
        var decision = new DecisionEvent(parse(json, value));
        exact(decision.event, "type", any -> type);
        JsonNode version = decision.event.path("version");
        if (!version.isInt() || version.intValue() != 1) {
            throw wrong("version");
        }
        exact(decision.data, "currency", any -> Money.CURRENCY);
        return decision;
    }

    UUID eventId() {
        return exact(event, "eventId", UUID::fromString);
    }

    UUID correlationId() {
        return exact(event, "correlationId", UUID::fromString);
    }

    Money amount() {
        return data("amount", amount -> new Money(new BigDecimal(amount)));
    }

    UUID id(String field) {
        return data(field, UUID::fromString);
    }

    <T> T data(String field, Function<String, T> reader) {
        return exact(data, field, reader);
    }

    private static JsonNode parse(JsonMapper json, String value) {
        if (value == null) {
            throw new IllegalArgumentException("The event has no value");
        }
        try {
            return json.readTree(value);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("The event is not valid JSON");
        }
    }

    /** Refuses any other way to write the same value, such as 077.77 or a short UUID, which Java would accept. */
    private static <T> T exact(JsonNode parent, String field, Function<String, T> reader) {
        JsonNode node = parent.path(field);
        if (!node.isString()) {
            throw wrong(field);
        }
        T value;
        try {
            value = reader.apply(node.stringValue());
        } catch (IllegalArgumentException e) {
            throw wrong(field);
        }
        if (!value.toString().equals(node.stringValue())) {
            throw wrong(field);
        }
        return value;
    }

    private static IllegalArgumentException wrong(String field) {
        return new IllegalArgumentException("The event has a missing or wrong " + field);
    }
}
