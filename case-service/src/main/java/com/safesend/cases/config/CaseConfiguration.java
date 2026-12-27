package com.safesend.cases.config;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
@OpenAPIDefinition(info = @Info(title = "SafeSend cases", version = "1",
        description = "Demo, no real money. Every call needs an access token of an analyst."))
@SecurityScheme(name = "token", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class CaseConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CaseConfiguration.class);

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
