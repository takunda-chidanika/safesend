package com.safesend.cases.config;

import com.safesend.cases.domain.WrongEvent;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

@Configuration
@OpenAPIDefinition(info = @Info(title = "SafeSend cases", version = "1",
        description = "Demo, no real money. Every call needs an access token of an analyst."))
@SecurityScheme(name = "token", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@EnableScheduling
class CaseConfiguration {

    /** By default Jackson quietly turns a number into text, so the number 1000000002 would pass as a note. */
    @Bean
    JsonMapperBuilderCustomizer textMustBeText() {
        return builder -> builder.withCoercionConfig(LogicalType.Textual, text -> text
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
    }

    /** The default listener writes the event into the log when sending fails. */
    @Bean
    ProducerListener<Object, Object> failuresWithoutPayload() {
        var listener = new LoggingProducerListener<Object, Object>();
        listener.setIncludeContents(false);
        return listener;
    }

    /**
     * For copies of wrong events, and for sending them again. The headers of a copy can push a large event over the usual
     * limit of 1 MB, so this producer and the topics of the copies allow 2 MB. Not a default candidate, so that Spring
     * Boot still makes the usual template for text.
     */
    @Bean(defaultCandidate = false)
    KafkaTemplate<byte[], byte[]> unchangedBytes(ProducerFactory<byte[], byte[]> producers) {
        return new KafkaTemplate<>(producers, Map.of(
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class,
                ProducerConfig.MAX_REQUEST_SIZE_CONFIG, 2_097_152));
    }

    /** For sending set-aside events again. For the same reasons as summaryThread: Kafka can take 30 seconds for each. */
    @Bean(defaultCandidate = false, destroyMethod = "shutdownNow")
    ScheduledExecutorService replayThread() {
        return SummaryConfiguration.ownThread("replays-");
    }

    /**
     * Sets an event aside after four tries, but only if the event itself is wrong. Anything else counts as an outage
     * and is tried again until it works, also an error that nobody expected. By default Spring gives up on every event
     * after ten attempts, and at once for some errors. The payment would then stay held, and no analyst would ever
     * see it.
     */
    @Bean
    DefaultErrorHandler setWrongEventsAsideAndRetryTheRest(ConsumerRecordRecoverer deadLetters) {
        var handler = new DefaultErrorHandler(onlyWrongEvents(deadLetters), growingWaits());
        handler.setClassifications(Map.of(), true);
        handler.setBackOffFunction((event, error) -> error instanceof WrongEvent ? threeMoreTries() : null);
        handler.setRetryListeners(new FailedEventLog());
        // Our own lines say where the event is. Spring's error would repeat the stack trace without that.
        handler.setLogLevel(KafkaException.Level.DEBUG);
        return handler;
    }

    /**
     * Spring starts to count again when the error changes, but not if the new one is of a superclass. So after three
     * tries of a wrong event, an outage that is a plain RuntimeException would count as the fourth. It is refused here.
     */
    private static ConsumerRecordRecoverer onlyWrongEvents(ConsumerRecordRecoverer deadLetters) {
        return (event, error) -> {
            if (!(error.getCause() instanceof WrongEvent)) {
                throw new IllegalStateException("Only a wrong event may be set aside");
            }
            deadLetters.accept(event, error);
        };
    }

    /** Far below Kafka's max.poll.interval.ms of five minutes, after which Kafka would take the partition away. */
    static BackOff growingWaits() {
        var waits = new ExponentialBackOff(1_000, 2);
        waits.setMaxInterval(30_000);
        return waits;
    }

    static BackOff threeMoreTries() {
        var waits = new ExponentialBackOff(1_000, 2);
        waits.setMaxAttempts(3);
        return waits;
    }
}
