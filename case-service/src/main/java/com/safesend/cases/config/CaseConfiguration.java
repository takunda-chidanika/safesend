package com.safesend.cases.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.KafkaException;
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

    private static final Logger log = LoggerFactory.getLogger(CaseConfiguration.class);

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
     * Tries a failed event again until it works. By default Spring gives up after ten attempts, and at once for some
     * errors. The payment would then stay held, and no analyst would ever see it.
     */
    @Bean
    DefaultErrorHandler neverSkipAnEvent() {
        var handler = new DefaultErrorHandler(growingWaits());
        handler.setClassifications(Map.of(), true);
        handler.setRetryListeners((event, error, attempt) -> log.error("Event {}-{}@{} failed on attempt {} and will be "
                + "tried again", event.topic(), event.partition(), event.offset(), attempt, error));
        // The line above says where the event is. Spring's own error would repeat the stack trace without that.
        handler.setLogLevel(KafkaException.Level.DEBUG);
        return handler;
    }

    /** Far below Kafka's max.poll.interval.ms of five minutes, after which Kafka would take the partition away. */
    static BackOff growingWaits() {
        var waits = new ExponentialBackOff(1_000, 2);
        waits.setMaxInterval(30_000);
        return waits;
    }
}
