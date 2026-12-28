package com.safesend.cases.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SummaryRetriesTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    private final SummaryRetries retries = new SummaryRetries();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();

    @Test
    void waitsLongerEachTimeUpToFiveMinutes() {
        var seconds = new ArrayList<Long>();
        for (int i = 0; i < 9; i++) {
            seconds.add(retries.failed(first, NOW).toSeconds());
        }

        assertThat(seconds).containsExactly(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L, 300L);
    }

    @Test
    void eachCaseWaitsOnItsOwnAndTheOneDueLongestComesFirst() {
        retries.failed(first, NOW);
        retries.failed(first, NOW);
        retries.failed(second, NOW);

        assertThat(retries.nextDue(NOW.plusSeconds(4))).isEmpty();
        assertThat(retries.nextDue(NOW.plusSeconds(5))).contains(second);
        assertThat(retries.nextDue(NOW.plusSeconds(60))).contains(second);
        retries.forget(second);
        assertThat(retries.nextDue(NOW.plusSeconds(9))).isEmpty();
        assertThat(retries.nextDue(NOW.plusSeconds(10))).contains(first);
        assertThat(retries.caseIds()).containsExactly(first);
    }

    @Test
    void startsAgainWithTheShortestWaitAfterASuccess() {
        retries.failed(first, NOW);
        retries.forget(first);

        assertThat(retries.failed(first, NOW)).hasSeconds(5);
    }
}
