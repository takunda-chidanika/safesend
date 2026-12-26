package com.safesend.wallet.messaging;

import com.safesend.wallet.domain.FraudDecision;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.enums.Decision;
import com.safesend.wallet.service.SettlementService;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the events of contracts/transfer.scored.v1.schema.json. Any exception makes Kafka deliver the event again.
 * The exceptions name the wrong field but never its value, and have no cause, because Jackson and Java repeat the value.
 */
@Component
class TransferScoredListener {

    private static final String TYPE = "transfer.scored";

    private final SettlementService settlements;
    private final JsonMapper json;

    TransferScoredListener(SettlementService settlements, JsonMapper json) {
        this.settlements = settlements;
        this.json = json;
    }

    /** Takes the raw record, so that nothing can fail before this method, where an error could show the content. */
    @KafkaListener(topics = TYPE)
    void on(ConsumerRecord<String, String> scored) {
        settlements.settle(read(scored.value()));
    }

    private FraudDecision read(String value) {
        JsonNode event = parse(value);
        exact(event, "type", any -> TYPE);
        if (!event.path("version").isInt() || event.path("version").intValue() != 1) {
            throw wrong("version");
        }
        JsonNode data = event.path("data");
        exact(data, "currency", any -> Money.CURRENCY);
        return new FraudDecision(
                exact(event, "eventId", UUID::fromString),
                exact(event, "correlationId", UUID::fromString),
                exact(data, "transferId", UUID::fromString),
                exact(data, "senderAccountId", UUID::fromString),
                exact(data, "recipientAccountId", UUID::fromString),
                exact(data, "amount", amount -> new Money(new BigDecimal(amount))),
                exact(data, "decision", Decision::valueOf));
    }

    private JsonNode parse(String value) {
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
