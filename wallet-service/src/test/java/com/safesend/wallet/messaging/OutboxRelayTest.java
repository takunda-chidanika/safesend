package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.safesend.wallet.WalletTest;
import com.safesend.wallet.repository.OutboxQueue;
import com.safesend.wallet.domain.OutboxEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.node.ObjectNode;

class OutboxRelayTest extends WalletTest {

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private OutboxQueue queue;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private JdbcConnectionDetails database;

    @Autowired
    private ScheduledTaskHolder schedule;

    private OutboxQueue otherQueue;
    private OutboxRelay otherRelay;
    private TestAccount sender;
    private TestAccount recipient;

    @BeforeEach
    void startASecondRelay() {
        relay.publishPending();
        otherQueue = new OutboxQueue(database);
        otherRelay = new OutboxRelay(otherQueue, kafka);
        sender = openAccount("1000.00");
        recipient = openAccount("1000.00");
    }

    @AfterEach
    void stopTheSecondRelay() {
        otherQueue.close();
    }

    @Test
    void sendsEachSendersEventsInOrderAndOnlyOnce() {
        for (int cents = 1; cents <= 5; cents++) {
            pay(sender, recipient, "1.0" + cents, newKey());
            pay(recipient, sender, "2.0" + cents, newKey());
        }

        relay.publishPending();
        relay.publishPending();

        assertThat(published(sender)).hasSize(5).isEqualTo(outboxPayloads(sender));
        assertThat(published(recipient)).hasSize(5).isEqualTo(outboxPayloads(recipient));
    }

    @Test
    void matchesTheContractWithNoExtraFields() throws IOException {
        pay(sender, recipient, "100.00", newKey());
        relay.publishPending();

        String event = published(sender).getFirst();

        assertThat(strictSchema().validate(event, InputFormat.JSON)).isEmpty();
        var data = JSON.readTree(event).get("data");
        assertThat(data.get("recipientAccountId").asString()).isEqualTo(recipient.id().toString());
        assertThat(data.get("amount").asString()).isEqualTo("100.00");
        String withExtraField = event.replace("\"data\":{", "\"data\":{\"senderName\":\"Invented Person\",");
        assertThat(strictSchema().validate(withExtraField, InputFormat.JSON)).isNotEmpty();
    }

    @Test
    void acceptsPaymentsWhileKafkaIsDownAndSendsThemAfterwards() {
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            assertThat(pay(sender, recipient, "1.00", newKey()).statusCode()).isEqualTo(202);
            assertThat(pay(sender, recipient, "2.00", newKey()).statusCode()).isEqualTo(202);
            relay.publishPending();
            assertThat(unsent()).isEqualTo(2);
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }

        relay.publishPending();

        assertThat(unsent()).isZero();
        // The attempt that timed out may still arrive, so a repeat is allowed. A gap or a swap is not.
        assertThat(published(sender).stream().distinct()).isEqualTo(outboxPayloads(sender));
    }

    @Test
    void onlyOneRelaySendsAndTheOtherTakesOverWhenItDies() {
        pay(sender, recipient, "1.00", newKey());
        otherRelay.publishPending();
        assertThat(published(sender)).isEmpty();

        killTheLockConnection();
        otherRelay.publishPending();
        assertThat(published(sender)).hasSize(1);

        pay(sender, recipient, "2.00", newKey());
        relay.publishPending();
        relay.publishPending();
        assertThat(published(sender)).hasSize(1);
        otherRelay.publishPending();
        assertThat(published(sender)).isEqualTo(outboxPayloads(sender));
    }

    @Test
    void aTakeoverBetweenSendingAndMarkingRepeatsTheSameEvent() {
        pay(sender, recipient, "1.00", newKey());
        pay(sender, recipient, "2.00", newKey());
        relayThatDiesAfterSending().publishPending();
        assertThat(unsent()).isEqualTo(2);

        otherRelay.publishPending();

        List<String> written = outboxPayloads(sender);
        assertThat(published(sender)).containsExactly(written.get(0), written.get(0), written.get(1));
    }

    @Test
    void isSwitchedOn() {
        assertThat(schedule.getScheduledTasks()).anyMatch(task -> task.toString().contains("OutboxRelay.publishPending"));
    }

    /** The active relay, losing its database connection after Kafka confirmed the event. */
    private OutboxRelay relayThatDiesAfterSending() {
        return new OutboxRelay(new OutboxQueue(database) {
            @Override
            public Optional<OutboxEvent> nextUnsent() {
                return queue.nextUnsent();
            }

            @Override
            public void markSent(long id) {
                killTheLockConnection();
                queue.markSent(id);
            }
        }, kafka);
    }

    private void killTheLockConnection() {
        assertThat(db.sql("SELECT pg_terminate_backend(pid, 5000) FROM pg_locks WHERE locktype = 'advisory' AND granted")
                .query(Boolean.class).list()).containsExactly(true);
    }

    private int unsent() {
        return db.sql("SELECT count(*) FROM outbox WHERE message_key = ? AND sent_at IS NULL")
                .param(sender.id().toString()).query(Integer.class).single();
    }

    /** Contracts are open for consumers. A producer must not send a field that they do not name. */
    private static Schema strictSchema() throws IOException {
        var schema = (ObjectNode) JSON.readTree(
                Files.readString(Path.of("../contracts/transfer.requested.v1.schema.json")));
        schema.put("additionalProperties", false);
        ((ObjectNode) schema.at("/properties/data")).put("additionalProperties", false);
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema);
    }
}
