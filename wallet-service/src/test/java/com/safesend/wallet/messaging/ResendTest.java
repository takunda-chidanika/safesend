package com.safesend.wallet.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.safesend.wallet.TestKeycloak;
import com.safesend.wallet.domain.ResendWaits;
import com.safesend.wallet.service.ResendService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;

/** Payments that wait too long, with the real waiting times. A test moves the time of the last sending back. */
class ResendTest extends EventTest {

    private record Entry(String actor, String entityType, String outcome, String reasonCode, UUID correlationId) { }

    @Autowired
    private ResendService resends;

    @Autowired
    private OutboxRelay relay;

    @BeforeEach
    void openTwoAccounts() {
        sender = openAccount("1000.00");
        recipient = openAccount("0.00");
    }

    @ParameterizedTest
    @CsvSource({
            "PENDING,   0, 59 minutes,  false", "PENDING,   0, 61 minutes, true",
            "IN_REVIEW, 0, 1439 minutes, false", "IN_REVIEW, 0, 1441 minutes, true",
            "PENDING,   1, 1439 minutes, false", "PENDING,   1, 1441 minutes, true",
            "IN_REVIEW, 5, 1439 minutes, false", "IN_REVIEW, 5, 1441 minutes, true",
            "COMPLETED, 0, 30 days, false", "REJECTED, 0, 30 days, false", "COMPLETED, 2, 30 days, false"})
    void sendsAgainOnlyAfterTheWaitAndOnlyWhatIsUnfinished(String status, int before, String age, boolean again) {
        UUID transfer = sentLongAgo(age);
        db.sql("UPDATE transfers SET status = ? WHERE id = ?").params(status, transfer).update();
        db.sql("UPDATE outbox SET resends = ? WHERE transfer_id = ?").params(before, transfer).update();

        resends.resendWaiting();

        assertThat(isUnsent(transfer)).isEqualTo(again);
        assertThat(resendsOf(transfer)).isEqualTo(again ? before + 1 : before);
        assertThat(entries(transfer)).hasSize(again ? 1 : 0);
    }

    @Test
    void leavesAnEventAloneThatStillWaitsForKafka() {
        UUID transfer = pending(sender, recipient, "1.00");
        db.sql("UPDATE outbox SET created_at = now() - interval '30 days' WHERE transfer_id = ?").param(transfer).update();

        resends.resendWaiting();

        assertThat(resendsOf(transfer)).isZero();
        assertThat(entries(transfer)).isEmpty();
    }

    @Test
    void sendsTheSameEventAndRecordsItUnderItsCorrelationId() {
        UUID transfer = sentLongAgo("2 hours");
        String original = outboxPayloads(sender).getFirst();

        resends.resendWaiting();
        resends.resendWaiting();
        send(transfer);
        resends.resendWaiting();

        assertThat(published(sender)).containsExactly(original, original);
        assertThat(entries(transfer)).containsExactly(new Entry("wallet-service", "TRANSFER", "RESENT", null,
                UUID.fromString(JSON.readTree(original).get("correlationId").asString())));
    }

    @Test
    void severalWalletsAtOnceSendItAgainOnce() throws Exception {
        List<UUID> transfers = List.of(sentLongAgo("2 hours"), sentLongAgo("2 hours"), sentLongAgo("2 hours"));
        Callable<Boolean> job = () -> {
            resends.resendWaiting();
            return true;
        };

        together(Collections.nCopies(8, job));

        assertThat(transfers).allSatisfy(transfer -> {
            assertThat(resendsOf(transfer)).isEqualTo(1);
            assertThat(entries(transfer)).hasSize(1);
        });
    }

    /** The locked one waits longest, so the job meets it first. */
    @Test
    void skipsAPaymentThatSomebodyElseHoldsInsteadOfWaiting() throws Exception {
        UUID held = sentLongAgo("3 hours");
        UUID free = sentLongAgo("2 hours");
        try (Connection other = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            other.setAutoCommit(false);
            other.createStatement().execute("SELECT 1 FROM transfers WHERE id = '" + held + "' FOR UPDATE");

            assertTimeoutPreemptively(Duration.ofSeconds(5), resends::resendWaiting);

            assertThat(resendsOf(held)).isZero();
            assertThat(resendsOf(free)).isEqualTo(1);
            other.rollback();
        }
        resends.resendWaiting();
        assertThat(resendsOf(held)).isEqualTo(1);
    }

    @Test
    void withoutItsAuditEntryNothingIsSentAgain() {
        UUID transfer = sentLongAgo("2 hours");
        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (outcome <> 'RESENT') NOT VALID").update();
        try {
            assertThatThrownBy(resends::resendWaiting).isInstanceOf(RuntimeException.class);
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertThat(isUnsent(transfer)).isFalse();
        assertThat(resendsOf(transfer)).isZero();
    }

    @Test
    void takesAtMostAHundredAtATimeAndTheLongestWaitingFirst() {
        UUID newest = sentLongAgo("25 hours");
        db.sql("""
                WITH copies AS (
                    INSERT INTO transfers SELECT gen_random_uuid(), sender_account_id, recipient_account_id, amount, status,
                        'copy-' || number, created_at FROM transfers, generate_series(1, 100) number WHERE id = :id
                    RETURNING id)
                INSERT INTO outbox (event_id, topic, message_key, payload, created_at, sent_at)
                SELECT gen_random_uuid(), topic, message_key, replace(payload, :id::text, copies.id::text), created_at,
                    now() - interval '40 days' FROM outbox, copies WHERE transfer_id = :id""")
                .param("id", newest).update();
        try {
            resends.resendWaiting();
            assertThat(unsentOfSender()).isEqualTo(100);
            assertThat(isUnsent(newest)).isFalse();

            resends.resendWaiting();
            assertThat(isUnsent(newest)).isTrue();
        } finally {
            db.sql("UPDATE outbox SET sent_at = now() WHERE message_key = ?").param(sender.id().toString()).update();
        }
    }

    /** A held payment may only wait for a person. Its warnings would hide the payments that are really stuck. */
    @ParameterizedTest
    @CsvSource({"PENDING, 2", "IN_REVIEW, 0"})
    void warnsOfAPendingPaymentFromTheThirdTimeOn(String status, int warnings, CapturedOutput output) {
        UUID transfer = pending(sender, recipient, AMOUNT);
        db.sql("UPDATE transfers SET status = ? WHERE id = ?").params(status, transfer).update();
        for (int time = 1; time <= 4; time++) {
            markSent(transfer, "25 hours");
            resends.resendWaiting();
            assertThat(linesWith(output, "Transfer " + transfer + " still waits")).isEqualTo(Math.min(warnings, Math.max(0, time - 2)));
        }
        assertThat(resendsOf(transfer)).isEqualTo(4);
        assertThat(linesWith(output, transfer + " still waits")).isEqualTo(warnings);
        assertNothingLeaked(output);
    }

    @Test
    void aLostRequestIsReplacedAndTheMoneyMovesOnce() {
        UUID transfer = sentLongAgo("2 hours");

        resends.resendWaiting();
        send(transfer);
        assertThat(published(sender)).hasSize(2);
        // Both copies are read after all. Fraud publishes the one decision that it saved for each.
        String decision = scored(transfer, "APPROVE", "1.00");
        publish(SCORED, 0, decision);
        publish(SCORED, 0, decision);

        waiting().untilAsserted(() -> assertThat(settlements(transfer)).containsExactly("COMPLETED", "REPLAYED"));
        assertPaidOnce(transfer);
        db.sql("UPDATE outbox SET sent_at = now() - interval '30 days' WHERE transfer_id = ?").param(transfer).update();
        resends.resendWaiting();
        assertThat(isUnsent(transfer)).isFalse();
    }

    /** The first scored event never arrives. The repeat is held, then a person approves, and fraud says REVIEW again. */
    @Test
    void aLostDecisionIsReplacedAndTheMoneyMovesOnce() {
        UUID transfer = sentLongAgo("2 hours");
        String review = scored(transfer, "REVIEW", "1.00");

        resends.resendWaiting();
        send(transfer);
        assertThat(published(sender)).hasSize(2);
        publish(SCORED, 0, review);
        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("IN_REVIEW"));

        markSent(transfer, "25 hours");
        resends.resendWaiting();
        send(transfer);
        assertThat(published(sender)).hasSize(3);
        publish(SCORED, 0, review);
        // Such as after fraud lost its database: a new decision for a payment that waits for a person.
        publish(SCORED, 0, scored(transfer, "APPROVE", "1.00"));
        waiting().untilAsserted(() ->
                assertThat(settlements(transfer)).containsExactly("IN_REVIEW", "REPLAYED", "IGNORED"));
        assertThat(status(transfer)).isEqualTo("IN_REVIEW");
        assertThat(reserved(sender)).isEqualTo("1.00");

        publish(RESOLVED, 0, resolved(transfer, "APPROVE", "1.00"));
        waiting().untilAsserted(() -> assertThat(status(transfer)).isEqualTo("COMPLETED"));
        assertPaidOnce(transfer);
    }

    /** A wallet of its own with short times, so that both timers run. The job hangs on a lock, and the relay does not. */
    @Test
    void theJobRunsByItselfAndDoesNotHoldUpTheRelay() throws Exception {
        UUID waitingTransfer = sentLongAgo("2 hours");
        db.sql("SELECT pg_terminate_backend(pid, 5000) FROM pg_locks WHERE locktype = 'advisory' AND granted")
                .query(Boolean.class).list();
        try (var wallet = startWallet("--wallet.relay.delay=200ms", "--wallet.resend.delay=200ms",
                "--spring.kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--" + ISSUER_PROPERTY + "=" + TestKeycloak.ISSUER, "--" + KEYS_PROPERTY + "=" + KEYCLOAK.keysUrl());
                Connection other = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            waiting().untilAsserted(() -> assertThat(published(sender)).hasSize(2));
            assertThat(resendsOf(waitingTransfer)).isEqualTo(1);

            UUID fresh = pending(sender, recipient, "2.00");
            waiting().untilAsserted(() -> assertThat(isUnsent(fresh)).isFalse());
            other.setAutoCommit(false);
            other.createStatement().execute("LOCK TABLE transfers IN ACCESS EXCLUSIVE MODE");
            waiting().until(() -> db.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Integer.class)
                    .single() > 0);
            db.sql("UPDATE outbox SET sent_at = NULL WHERE transfer_id = ?").param(fresh).update();

            waiting().untilAsserted(() -> assertThat(isUnsent(fresh)).isFalse());
            other.rollback();
        } finally {
            // The shared relay lost its connection. Its first call notices, and the second takes the lock again.
            relay.publishPending();
            relay.publishPending();
        }
    }

    @ParameterizedTest
    @CsvSource({"PT0S, PT1H, PT1H", "PT1H, PT-1S, PT1H", "PT1H, PT1H, PT0S"})
    void refusesToRunWithoutAWait(Duration pending, Duration inReview, Duration again) {
        assertThatThrownBy(() -> new ResendWaits(pending, inReview, again)).isInstanceOf(IllegalArgumentException.class);
    }

    private UUID sentLongAgo(String age) {
        UUID transfer = pending(sender, recipient, "1.00");
        send(transfer);
        markSent(transfer, age);
        return transfer;
    }

    /** More than one try, because the relay's connection may have been cut by an earlier test. */
    private void send(UUID transfer) {
        waiting().until(() -> {
            relay.publishPending();
            return !isUnsent(transfer);
        });
    }

    private void markSent(UUID transfer, String age) {
        db.sql("UPDATE outbox SET sent_at = now() - ?::interval WHERE transfer_id = ?").params(age, transfer).update();
    }

    private void assertPaidOnce(UUID transfer) {
        assertThat(ledger(transfer)).hasSize(2);
        assertThat(balance(sender)).isEqualTo("999.00");
        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(balance(recipient)).isEqualTo("1.00");
    }

    private boolean isUnsent(UUID transfer) {
        return db.sql("SELECT sent_at IS NULL FROM outbox WHERE transfer_id = ?").param(transfer)
                .query(Boolean.class).single();
    }

    private int unsentOfSender() {
        return db.sql("SELECT count(*) FROM outbox WHERE message_key = ? AND sent_at IS NULL")
                .param(sender.id().toString()).query(Integer.class).single();
    }

    private int resendsOf(UUID transfer) {
        return db.sql("SELECT resends FROM outbox WHERE transfer_id = ?").param(transfer).query(Integer.class).single();
    }

    private List<Entry> entries(UUID transfer) {
        return db.sql("""
                SELECT actor, entity_type, outcome, reason_code, correlation_id FROM audit_log
                WHERE entity_id = ? AND action = 'RESEND_TRANSFER' ORDER BY id""").param(transfer)
                .query(Entry.class).list();
    }
}
