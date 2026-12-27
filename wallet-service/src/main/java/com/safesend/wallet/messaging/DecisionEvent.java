package com.safesend.wallet.messaging;

import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.WrongEventReason;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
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

    static DecisionEvent read(JsonMapper json, String type, byte[] value) {
        var decision = new DecisionEvent(parse(json, value));
        exact(decision.event, "type", any -> type);
        JsonNode version = decision.event.path("version");
        if (!version.isInt() || version.intValue() != 1) {
            throw wrong("version");
        }
        exact(decision.data, "currency", any -> Money.CURRENCY);
        if (decision.id("senderAccountId").equals(decision.id("recipientAccountId"))) {
            throw unreadable("The event has the same sender and recipient");
        }
        return decision;
    }

    /** For the audit entry of a wrong event, of which this part may still be right. */
    static Optional<UUID> findCorrelationId(JsonMapper json, byte[] value) {
        try {
            return Optional.of(new DecisionEvent(parse(json, value)).correlationId());
        } catch (WrongEvent e) {
            return Optional.empty();
        }
    }

    UUID eventId() {
        return exact(event, "eventId", UUID::fromString);
    }

    UUID correlationId() {
        return exact(event, "correlationId", UUID::fromString);
    }

    Money amount() {
        Money amount = data("amount", text -> new Money(new BigDecimal(text)));
        if (amount.isZero()) {
            throw wrong("amount");
        }
        return amount;
    }

    UUID id(String field) {
        return data(field, UUID::fromString);
    }

    <T> T data(String field, Function<String, T> reader) {
        return exact(data, field, reader);
    }

    /** Strict about UTF-8 too. Java would otherwise replace damaged bytes and carry on. */
    private static JsonNode parse(JsonMapper json, byte[] value) {
        if (value == null) {
            throw unreadable("The event has no value");
        }
        try {
            return json.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(value)).toString());
        } catch (CharacterCodingException e) {
            throw unreadable("The event is not UTF-8");
        } catch (JacksonException e) {
            // Also for JSON that is nested too deep or has too long a number, because Jackson limits both.
            throw unreadable("The event is not valid JSON");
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

    private static WrongEvent wrong(String field) {
        return unreadable("The event has a missing or wrong " + field);
    }

    private static WrongEvent unreadable(String message) {
        return new WrongEvent(WrongEventReason.UNREADABLE_EVENT, message);
    }
}
