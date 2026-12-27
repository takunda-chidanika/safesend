package com.safesend.cases.messaging;

import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.domain.WrongEvent;
import com.safesend.cases.enums.DecidedBy;
import com.safesend.cases.enums.Decision;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.service.CaseOpeningService;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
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
 * Reads the events of contracts/transfer.scored.v1.schema.json. Any exception makes Kafka deliver the event again, and
 * a WrongEvent sets it aside in the end.
 *
 * <p>The exceptions name the wrong field but never its value, and have no cause, because Jackson and Java repeat the
 * value.
 */
@Component
class TransferScoredListener {

    private static final String TYPE = "transfer.scored";
    /** The same as utcTime in the contract. */
    private static final Pattern UTC_TIME =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?Z");

    /** 13 digits, the point and 2 decimals, as in the contract. */
    private static final int LONGEST_AMOUNT = 16;

    private final CaseOpeningService cases;
    private final JsonMapper json;

    TransferScoredListener(CaseOpeningService cases, JsonMapper json) {
        this.cases = cases;
        this.json = json;
    }

    /**
     * Takes the raw record, so that nothing can fail before this method, where an error could show the content. Bytes
     * and not text, because a wrong event is copied exactly as it came.
     */
    @KafkaListener(topics = TYPE)
    void on(ConsumerRecord<byte[], byte[]> scored) {
        JsonNode event = parse(json, scored.value());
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

    /** For the audit entry of a wrong event, of which this part may still be right. */
    static Optional<UUID> findCorrelationId(JsonMapper json, byte[] value) {
        try {
            return Optional.of(exact(parse(json, value), "correlationId", UUID::fromString));
        } catch (WrongEvent e) {
            return Optional.empty();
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

    /**
     * HeldPayment refuses what cannot exist, such as the same account twice. Here that can only come from the event.
     * The same refusal for a case in the database would be this service's own fault, so HeldPayment throws no WrongEvent.
     */
    private static HeldPayment payment(JsonNode data) {
        exact(data, "currency", any -> Money.CURRENCY);
        try {
            return new HeldPayment(
                    exact(data, "transferId", UUID::fromString),
                    exact(data, "senderAccountId", UUID::fromString),
                    exact(data, "recipientAccountId", UUID::fromString),
                    exact(data, "amount", TransferScoredListener::money),
                    score(data.path("score")),
                    reasons(data.path("reasons")),
                    exact(data, "decidedBy", DecidedBy::valueOf));
        } catch (IllegalArgumentException e) {
            throw unreadable(e.getMessage());
        }
    }

    /** Checks the length first. Java needs many seconds for a number of a million digits, and others wait behind it. */
    private static Money money(String amount) {
        if (amount.length() > LONGEST_AMOUNT) {
            throw wrong("amount");
        }
        return new Money(new BigDecimal(amount));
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
