package com.safesend.wallet.domain;

import java.time.Duration;
import java.util.stream.Stream;

/**
 * How long after the last sending a waiting payment is sent again.
 *
 * @param pending for the first time, while fraud has not decided
 * @param inReview for the first time, while a person has to decide
 * @param again for every later time
 */
public record ResendWaits(Duration pending, Duration inReview, Duration again) {

    public ResendWaits {
        if (Stream.of(pending, inReview, again).anyMatch(wait -> !wait.isPositive())) {
            throw new IllegalArgumentException("Without a wait, the same payments would be sent again all the time");
        }
    }
}
