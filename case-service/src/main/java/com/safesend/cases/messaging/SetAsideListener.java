package com.safesend.cases.messaging;

import com.safesend.cases.domain.EventPosition;
import com.safesend.cases.domain.SetAsideCopy;
import com.safesend.cases.enums.EventReader;
import com.safesend.cases.enums.WrongEventReason;
import com.safesend.cases.service.SetAsideEventService;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Saves what the three services set aside, see contracts/README.md. It never throws a WrongEvent, and only that sets an
 * event aside. So a failure is tried again without end, and nothing goes round in a circle.
 */
@Component
class SetAsideListener {

    /** The same as in infra/kafka/dead_letters.py. Anything else is neither used nor repeated in the log. */
    private static final Map<String, Pattern> HEADERS = Map.of(
            "safesend-original-topic", Pattern.compile("[a-z]+[.][a-z]+"),
            "safesend-original-partition", Pattern.compile("0|[1-9][0-9]{0,9}"),
            "safesend-original-offset", Pattern.compile("0|[1-9][0-9]{0,18}"),
            "safesend-reason", Pattern.compile("UNREADABLE_EVENT|UNKNOWN_TRANSFER|DETAILS_DO_NOT_MATCH|EVENT_ID_REUSED"),
            "safesend-set-aside-at",
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?Z"));
    /** As much as the dead-letter topics take. Only a compressed event can be larger, once it is unpacked. */
    private static final int MOST_BYTES = 2_097_152;
    private static final Logger log = LoggerFactory.getLogger(SetAsideListener.class);

    private final SetAsideEventService events;
    private final JsonMapper json;

    SetAsideListener(SetAsideEventService events, JsonMapper json) {
        this.events = events;
        this.json = json;
    }

    /** With its own group and thread, so that it cannot hold up the listener that opens cases. */
    @KafkaListener(id = "set-aside-events", groupId = "${spring.kafka.consumer.group-id}-set-aside", concurrency = "1",
            topics = {"wallet.dead-letter", "cases.dead-letter", "fraud.dead-letter"})
    void on(ConsumerRecord<byte[], byte[]> letter) {
        read(letter).ifPresentOrElse(events::save, () -> log.warn(
                "Dead letter {} was not saved, because its headers are not as agreed or it is too large",
                new EventPosition(letter.topic(), letter.partition(), letter.offset())));
    }

    private Optional<SetAsideCopy> read(ConsumerRecord<byte[], byte[]> letter) {
        if (isTooLarge(letter.key()) || isTooLarge(letter.value())) {
            return Optional.empty(); // Before parsing, which needs many times that memory. An Error would repeat for ever.
        }
        Map<String, String> headers = agreedHeaders(letter);
        var service = EventReader.valueOf(letter.topic().split("[.]")[0].toUpperCase(Locale.ROOT));
        if (headers.isEmpty() || !service.reads(headers.get("safesend-original-topic"))) {
            return Optional.empty();
        }
        try {
            var position = new EventPosition(headers.get("safesend-original-topic"),
                    Integer.parseInt(headers.get("safesend-original-partition")),
                    Long.parseLong(headers.get("safesend-original-offset")));
            return Optional.of(new SetAsideCopy(service, position,
                    WrongEventReason.valueOf(headers.get("safesend-reason")),
                    Instant.parse(headers.get("safesend-set-aside-at")),
                    TransferScoredListener.findCorrelationId(json, letter.value()).orElse(position.id()),
                    letter.key(), letter.value()));
        } catch (NumberFormatException | DateTimeException e) {
            // The right shape, but a number that is too large or a day that does not exist.
            return Optional.empty();
        }
    }

    private static boolean isTooLarge(byte[] content) {
        return content != null && content.length > MOST_BYTES;
    }

    /** All of them, each once and in the right shape, or none. */
    private static Map<String, String> agreedHeaders(ConsumerRecord<?, ?> letter) {
        var found = new HashMap<String, String>();
        int count = 0;
        for (var header : letter.headers()) {
            count++;
            byte[] value = header.value() == null ? new byte[0] : header.value();
            found.put(header.key(), new String(value, StandardCharsets.UTF_8));
        }
        boolean agreed = count == HEADERS.size() && found.keySet().equals(HEADERS.keySet())
                && HEADERS.entrySet().stream().allMatch(each ->
                        each.getValue().matcher(found.get(each.getKey())).matches());
        return agreed ? found : Map.of();
    }
}
