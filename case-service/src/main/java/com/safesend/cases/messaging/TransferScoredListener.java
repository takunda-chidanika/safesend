package com.safesend.cases.messaging;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.enums.DecidedBy;
import com.safesend.cases.enums.Decision;
import com.safesend.cases.service.CaseOpeningService;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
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
    /** The same as utcTime in the contract. */
    private static final Pattern UTC_TIME =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?Z");

    private final CaseOpeningService cases;
    private final JsonMapper json;

    TransferScoredListener(CaseOpeningService cases, JsonMapper json) {
        this.cases = cases;
        this.json = json;
    }

    /** Takes the raw record, so that nothing can fail before this method, where an error could show the content. */
    @KafkaListener(topics = TYPE)
    void on(ConsumerRecord<String, String> scored) {
        JsonNode event = parse(scored.value());
        exact(event, "type", any -> TYPE);
        if (!event.path("version").isInt() || event.path("version").intValue() != 1) {
            throw wrong("version");
        }
        // Only a payment that waits for a person needs a case. The rest of any other event is not looked at.
        if (exact(event.path("data"), "decision", Decision::valueOf) == Decision.REVIEW) {
            cases.open(new ReviewRequest(
                    exact(event, "eventId", UUID::fromString),
                    exact(event, "correlationId", UUID::fromString),
                    heldSince(event),
                    payment(event.path("data"))));
        }
    }

    /** Java's own reader alone would also take other forms, such as another offset or no seconds. */
    private static Instant heldSince(JsonNode event) {
        String text = exact(event, "occurredAt", Function.identity());
        if (!UTC_TIME.matcher(text).matches()) {
            throw wrong("occurredAt");
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeException e) {
            throw wrong("occurredAt");
        }
    }

    private static HeldPayment payment(JsonNode data) {
        exact(data, "currency", any -> Money.CURRENCY);
        return new HeldPayment(
                exact(data, "transferId", UUID::fromString),
                exact(data, "senderAccountId", UUID::fromString),
                exact(data, "recipientAccountId", UUID::fromString),
                exact(data, "amount", amount -> new Money(new BigDecimal(amount))),
                score(data.path("score")),
                reasons(data.path("reasons")),
                exact(data, "decidedBy", DecidedBy::valueOf));
    }

    /** The old rule sends null. A missing score is something else, and an error. */
    private static Optional<Integer> score(JsonNode score) {
        if (score.isNull()) {
            return Optional.empty();
        }
        if (!score.isInt()) {
            throw wrong("score");
        }
        return Optional.of(score.intValue());
    }

    private static List<String> reasons(JsonNode reasons) {
        if (!reasons.isArray() || !reasons.valueStream().allMatch(JsonNode::isString)) {
            throw wrong("reasons");
        }
        return reasons.valueStream().map(JsonNode::stringValue).toList();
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
