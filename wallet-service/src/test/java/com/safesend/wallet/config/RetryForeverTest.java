package com.safesend.wallet.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;

class RetryForeverTest {

    /** The exceptions after which Spring Kafka skips the event, unless it is told not to. */
    static List<Class<? extends Throwable>> skippedByDefault() {
        return DefaultErrorHandler.defaultFatalExceptionsList();
    }

    @ParameterizedTest
    @MethodSource("skippedByDefault")
    void neverSkipsAnEvent(Class<? extends Exception> type) {
        var failure = new ListenerExecutionFailedException("failed", mock(type));
        var event = new ConsumerRecord<>("transfer.scored", 0, 0L, "key", "value");

        boolean skipped = new WalletConfiguration().neverSkipAnEvent()
                .handleOne(failure, event, null, mock(MessageListenerContainer.class));

        assertThat(skipped).isFalse();
    }

    @Test
    void waitsOneSecondAtFirstAndThirtyAtMostWithoutEnd() {
        var waits = WalletConfiguration.growingWaits().start();
        var seconds = new ArrayList<Long>();
        LongStream.range(0, 10_000).forEach(i -> seconds.add(waits.nextBackOff() / 1000));

        assertThat(seconds).startsWith(1L, 2L, 4L, 8L, 16L, 30L, 30L).endsWith(30L);
    }
}
