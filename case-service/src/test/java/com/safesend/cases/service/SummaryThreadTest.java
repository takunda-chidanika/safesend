package com.safesend.cases.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.safesend.cases.CaseTest;
import com.safesend.cases.TestFraud;
import com.safesend.cases.TestKeycloak;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/** A whole service with its real timers, on a database of its own, because each database has only one active relay. */
@ExtendWith(OutputCaptureExtension.class)
class SummaryThreadTest extends CaseTest {

    private static final String DATABASE = "summary_thread";

    private final TestFraud fraud = new TestFraud();

    @BeforeEach
    void createTheDatabase() {
        db.sql("DROP DATABASE IF EXISTS " + DATABASE).update();
        db.sql("CREATE DATABASE " + DATABASE).update();
    }

    @AfterEach
    void stopFraud() {
        fraud.close();
    }

    /** One try may take 25 seconds here. Everything else is done long before that. */
    @Test
    void aHangingSummaryDelaysNeitherADecisionNorTheRelayNorTheStop(CapturedOutput output) {
        UUID transfer = UUID.randomUUID();
        fraud.answer(transfer, fraud.hanging());
        ConfigurableApplicationContext service = start(fraud.arguments());
        long asked;
        try {
            UUID id = insertCase(service, transfer);
            await().atMost(Duration.ofSeconds(20)).until(() -> fraud.asked(transfer) == 1);
            asked = System.nanoTime();

            assertThat(health(service)).isEqualTo(200);
            assertThat(decide(service, id)).isEqualTo(200);
            waitForTheRelay(service);
        } finally {
            service.close();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - asked)).isLessThan(Duration.ofSeconds(15));
        assertThat(fraud.asked()).containsExactly(transfer);
        assertThat(output.getAll()).as("stopping is no failure").doesNotContain("No summary for case", "cannot be read");
    }

    /** The lock makes the job that sends set-aside events again wait for its first answer. */
    @Test
    void aHangingReplayDelaysNeitherADecisionNorTheRelay() {
        try (var service = start("--cases.replays.delay=100ms")) {
            UUID id = insertCase(service, UUID.randomUUID());
            service.getBean(TransactionOperations.class).executeWithoutResult(status -> {
                service.getBean(JdbcClient.class).sql("LOCK TABLE set_aside_events IN ACCESS EXCLUSIVE MODE").update();
                await().atMost(Duration.ofSeconds(10)).until(() -> db.sql("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE wait_event_type = 'Lock' AND query LIKE '%set_aside_events%requested_at%'""")
                        .query(Integer.class).single() > 0);

                assertThat(decide(service, id)).isEqualTo(200);
                waitForTheRelay(service);
            });
        }
    }

    @Test
    void casesAreDecidedWhileFraudAndKeycloakAreDownFromTheStart() {
        try (var service = start()) {
            UUID id = insertCase(service, UUID.randomUUID());

            assertThat(health(service)).isEqualTo(200);
            assertThat(decide(service, id)).isEqualTo(200);
            waitForTheRelay(service);
        }
    }

    @Test
    void theTimerFetchesSummariesByItself() {
        try (var service = start(fraud.arguments())) {
            insertCase(service, UUID.randomUUID());

            await().atMost(Duration.ofSeconds(20)).until(() -> count(service, "case_summaries") == 1);
        }
    }

    private static ConfigurableApplicationContext start(String... more) {
        return startService(Stream.concat(Stream.of(
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + DATABASE),
                "--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--spring.kafka.consumer.group-id=" + UUID.randomUUID(),
                "--spring.kafka.consumer.auto-offset-reset=latest",
                "--cases.relay.delay=100ms", "--cases.summaries.delay=100ms",
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl()),
                Stream.of(more)).toArray(String[]::new));
    }

    private static UUID insertCase(ConfigurableApplicationContext service, UUID transfer) {
        UUID id = UUID.randomUUID();
        service.getBean(JdbcClient.class).sql("""
                INSERT INTO cases (id, transfer_id, sender_account_id, recipient_account_id, amount, currency, reasons,
                    decided_by, correlation_id, status, held_since, opened_at)
                VALUES (?, ?, gen_random_uuid(), gen_random_uuid(), 5000.00, 'USD', '{A_RULE}', 'OLD',
                    gen_random_uuid(), 'OPEN', now(), now())""").params(id, transfer).update();
        return id;
    }

    private static void waitForTheRelay(ConfigurableApplicationContext service) {
        await().atMost(Duration.ofSeconds(10)).until(() -> count(service, "outbox WHERE sent_at IS NOT NULL") == 1);
    }

    private static int count(ConfigurableApplicationContext service, String rows) {
        return service.getBean(JdbcClient.class).sql("SELECT count(*) FROM " + rows).query(Integer.class).single();
    }

    private int decide(ConfigurableApplicationContext service, UUID id) {
        return send(as(analystToken(), uri(service, "/api/cases/" + id + "/resolve"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                        "{\"decision\":\"APPROVE\",\"note\":\"Checked\"}")).build()).statusCode();
    }
}
