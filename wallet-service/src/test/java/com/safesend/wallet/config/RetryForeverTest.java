package com.safesend.wallet.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.WrongEventReason;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.util.backoff.BackOff;

class RetryForeverTest {

    private static final Exception WRONG = new WrongEvent(WrongEventReason.UNREADABLE_EVENT, "wrong");

    private final List<Exception> setAside = new ArrayList<>();
    private final DefaultErrorHandler handler = new WalletConfiguration()
            .setWrongEventsAsideAndRetryTheRest((event, error) -> setAside.add((Exception) error.getCause()));

    /** The exceptions after which Spring Kafka skips the event, unless it is told not to. */
    static List<Class<? extends Throwable>> skippedByDefault() {
        return DefaultErrorHandler.defaultFatalExceptionsList();
    }

    @ParameterizedTest
    @MethodSource("skippedByDefault")
    void neverSkipsAnEvent(Class<? extends Exception> type) {
        assertThat(fail(mock(type))).isFalse();
        assertThat(setAside).isEmpty();
    }

    @Test
    void setsAWrongEventAsideAfterFourTries() {
        assertThat(List.of(fail(WRONG), fail(WRONG), fail(WRONG), fail(WRONG)))
                .containsExactly(false, false, false, true);
        assertThat(setAside).containsExactly(WRONG);
    }

    /** Outages between the tries do not use them up, whatever their class. */
    static Stream<Exception> outages() {
        return Stream.of(new IllegalStateException("unknown"), new IllegalArgumentException("unknown"),
                new RuntimeException("a superclass of WrongEvent"));
    }

    @ParameterizedTest
    @MethodSource("outages")
    void anOutageInTheMiddleDoesNotUseUpATry(Exception outage) {
        Stream.of(WRONG, outage, WRONG, WRONG, outage, outage, WRONG, WRONG, WRONG).forEach(error ->
                assertThat(fail(error)).isFalse());
        assertThat(setAside).isEmpty();

        assertThat(fail(WRONG)).isTrue();
        assertThat(setAside).containsExactly(WRONG);
    }

    @Test
    void triesAgainWithoutEndWhenSettingAsideFails() {
        var calls = new ArrayList<Exception>();
        var broken = new WalletConfiguration().setWrongEventsAsideAndRetryTheRest((event, error) -> {
            calls.add(error);
            throw new IllegalStateException("Kafka is down");
        });

        for (int i = 0; i < 4 * 12; i++) {
            assertThat(fail(broken, WRONG)).isFalse();
        }

        assertThat(calls).hasSize(12);
    }

    @Test
    void waitsOneSecondAtFirstAndThirtyAtMostWithoutEnd() {
        assertThat(seconds(WalletConfiguration.growingWaits(), 10_000))
                .startsWith(1L, 2L, 4L, 8L, 16L, 30L, 30L).endsWith(30L).doesNotContain(0L);
    }

    @Test
    void waitsOneTwoAndFourSecondsForAWrongEvent() {
        assertThat(seconds(WalletConfiguration.threeMoreTries(), 3)).containsExactly(1L, 2L, 4L);
        var waits = WalletConfiguration.threeMoreTries().start();
        LongStream.range(0, 3).forEach(i -> waits.nextBackOff());
        assertThat(waits.nextBackOff()).isEqualTo(-1);
    }

    private static List<Long> seconds(BackOff backOff, int times) {
        var waits = backOff.start();
        var seconds = new ArrayList<Long>();
        LongStream.range(0, times).forEach(i -> seconds.add(waits.nextBackOff() / 1000));
        return seconds;
    }

    private boolean fail(Exception error) {
        return fail(handler, error);
    }

    /** The container counts as stopped, so that Spring does not wait between the tries. */
    private static boolean fail(DefaultErrorHandler handler, Exception error) {
        var event = new ConsumerRecord<>("transfer.scored", 0, 0L, "key", "value");
        return handler.handleOne(new ListenerExecutionFailedException("failed", error), event, null,
                mock(MessageListenerContainer.class));
    }
}
