package com.safesend.wallet.messaging;

import com.safesend.wallet.domain.FraudDecision;
import com.safesend.wallet.enums.Decision;
import com.safesend.wallet.service.SettlementService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the events of contracts/transfer.scored.v1.schema.json. Any exception makes Kafka deliver the event again, and
 * a WrongEvent sets it aside in the end.
 */
@Component
class TransferScoredListener {

    private static final String TYPE = "transfer.scored";

    private final SettlementService settlements;
    private final JsonMapper json;

    TransferScoredListener(SettlementService settlements, JsonMapper json) {
        this.settlements = settlements;
        this.json = json;
    }

    /**
     * Takes the raw record, so that nothing can fail before this method, where an error could show the content. Bytes
     * and not text, because a wrong event is copied exactly as it came.
     */
    @KafkaListener(topics = TYPE)
    void on(ConsumerRecord<byte[], byte[]> scored) {
        settlements.settle(read(scored.value()));
    }

    private FraudDecision read(byte[] value) {
        var event = DecisionEvent.read(json, TYPE, value);
        return new FraudDecision(event.eventId(), event.correlationId(), event.id("transferId"),
                event.id("senderAccountId"), event.id("recipientAccountId"), event.amount(),
                event.data("decision", Decision::valueOf));
    }
}
