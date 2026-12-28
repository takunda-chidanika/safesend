package com.safesend.cases.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The cases that got no summary yet, and when to ask again. Each one waits on its own, so a case that always fails
 * holds up no other. Kept in memory: after a restart each case is simply asked for once more. For one thread only.
 */
public class SummaryRetries {

    private static final Duration FIRST_WAIT = Duration.ofSeconds(5);
    private static final Duration LONGEST_WAIT = Duration.ofMinutes(5);

    private record Retry(Instant due, Duration pause) { }

    private final Map<UUID, Retry> retries = new HashMap<>();

    /** Returns how long this case waits now: twice as long as the last time, up to a limit. */
    public Duration failed(UUID caseId, Instant now) {
        Retry last = retries.get(caseId);
        Duration pause = last == null ? FIRST_WAIT : last.pause().multipliedBy(2);
        if (pause.compareTo(LONGEST_WAIT) > 0) {
            pause = LONGEST_WAIT;
        }
        retries.put(caseId, new Retry(now.plus(pause), pause));
        return pause;
    }

    /** The case that has been due for the longest time. */
    public Optional<UUID> nextDue(Instant now) {
        return retries.entrySet().stream()
                .filter(entry -> !entry.getValue().due().isAfter(now))
                .min(Comparator.comparing(entry -> entry.getValue().due()))
                .map(Map.Entry::getKey);
    }

    public Set<UUID> caseIds() {
        return Set.copyOf(retries.keySet());
    }

    public void forget(UUID caseId) {
        retries.remove(caseId);
    }
}
