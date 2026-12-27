package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.Decision;
import com.safesend.wallet.enums.WrongEventReason;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class DecisionEventTest {

    private static final JsonMapper JSON = new JsonMapper();
    private static final String VALID = """
            {"eventId":"33333333-3333-4333-8333-333333333333","type":"transfer.scored","version":1,\
            "correlationId":"44444444-4444-4444-8444-444444444444",\
            "data":{"transferId":"55555555-5555-4555-8555-555555555555",\
            "senderAccountId":"11111111-1111-4111-8111-111111111111",\
            "recipientAccountId":"22222222-2222-4222-8222-222222222222","amount":"9999999999999.99","currency":"USD",\
            "decision":"APPROVE"}}""";

    @Test
    void acceptsTheLargestAmountOfTheContract() {
        assertThat(read(VALID).amount()).hasToString("9999999999999.99");
        readEverything(VALID);
    }

    /** Java needs many seconds to turn a million digits into a number, and the event would hold its partition. */
    @ParameterizedTest
    @ValueSource(strings = {"amount", "eventId", "correlationId", "transferId", "senderAccountId", "recipientAccountId",
            "currency", "type", "decision"})
    void refusesAMillionDigitsAtOnce(String field) {
        String event = VALID.replaceFirst("\"" + field + "\":\"[^\"]*\"",
                "\"" + field + "\":\"" + "7".repeat(1_000_000) + ".77\"");
        assertThat(event).hasSizeGreaterThan(1_000_000);

        WrongEvent wrong = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> assertThrows(WrongEvent.class, () -> readEverything(event)));

        assertThat(wrong.reason()).isEqualTo(WrongEventReason.UNREADABLE_EVENT);
        assertThat(wrong.getMessage()).isEqualTo("The event has a missing or wrong " + field);
    }

    private static DecisionEvent read(String event) {
        return DecisionEvent.read(JSON, "transfer.scored", event.getBytes(StandardCharsets.UTF_8));
    }

    private static void readEverything(String text) {
        DecisionEvent event = read(text);
        event.amount();
        event.eventId();
        event.correlationId();
        event.id("transferId");
        event.data("decision", Decision::valueOf);
    }
}
