package com.safesend.wallet.messaging;

import com.safesend.wallet.domain.AnalystDecision;
import com.safesend.wallet.enums.Resolution;
import com.safesend.wallet.service.SettlementService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the events of contracts/case.resolved.v1.schema.json. Any exception makes Kafka deliver the event again, and
 * a WrongEvent sets it aside in the end. It has its own threads, so that a bad event here does not hold back fraud's
 * decisions, or the other way around.
 */
@Component
class CaseResolvedListener {

    private static final String TYPE = "case.resolved";

    private final SettlementService settlements;
    private final JsonMapper json;

    CaseResolvedListener(SettlementService settlements, JsonMapper json) {
        this.settlements = settlements;
        this.json = json;
    }

    /**
     * Takes the raw record, so that nothing can fail before this method, where an error could show the content. Bytes
     * and not text, because a wrong event is copied exactly as it came.
     */
    @KafkaListener(topics = TYPE)
    void on(ConsumerRecord<byte[], byte[]> resolved) {
        settlements.settle(read(resolved.value()));
    }

    private AnalystDecision read(byte[] value) {
        var event = DecisionEvent.read(json, TYPE, value);
        return new AnalystDecision(event.eventId(), event.correlationId(), event.id("transferId"),
                event.id("senderAccountId"), event.id("recipientAccountId"), event.amount(),
                event.data("decision", Resolution::valueOf), event.id("resolvedBy"));
    }
}
