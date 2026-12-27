package com.safesend.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.wallet.WalletTest;
import com.safesend.wallet.domain.AnalystDecision;
import com.safesend.wallet.domain.FraudDecision;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.TransferDecision;
import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.Decision;
import com.safesend.wallet.enums.Resolution;
import com.safesend.wallet.enums.WrongEventReason;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/** Each payment starts as PENDING, when the analyst's decision overtook fraud's, or as IN_REVIEW. */
class AnalystDecisionTest extends WalletTest {

    private record Audit(String actor, String entityType, String outcome, String reasonCode, UUID correlationId) { }

    @Autowired
    private SettlementService settlements;

    private final UUID analyst = UUID.randomUUID();
    private TestAccount sender;
    private TestAccount recipient;

    /** The second reservation shows that exactly one amount is paid or released. */
    @BeforeEach
    void openTwoAccountsWithAnotherPaymentWaiting() {
        sender = openAccount("1000.00");
        recipient = openAccount(UUID.randomUUID(), "1000.00");
        pending(sender, recipient, "250.00");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void approvalMovesTheMoney(String status) {
        UUID transfer = waiting(status);

        settlements.settle(resolution(transfer, Resolution.APPROVE));

        assertPaidOnce(transfer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void rejectionReleasesExactlyWhatWasReserved(String status) {
        UUID transfer = waiting(status);

        settlements.settle(resolution(transfer, Resolution.REJECT));

        assertReleasedOnce(transfer);
        assertThat(pay(sender, recipient, "750.01", newKey()).statusCode()).isEqualTo(422);
        assertThat(pay(sender, recipient, "750.00", newKey()).statusCode()).isEqualTo(202);
    }

    @ParameterizedTest
    @CsvSource({"PENDING, APPROVE, COMPLETED", "PENDING, REJECT, REJECTED", "IN_REVIEW, APPROVE, COMPLETED",
            "IN_REVIEW, REJECT, REJECTED"})
    void recordsTheAnalystTheRepeatAndALaterDecision(String status, Resolution resolution, String outcome) {
        UUID transfer = waiting(status);
        AnalystDecision event = resolution(transfer, resolution);
        AnalystDecision later = resolution(transfer, resolution);

        settlements.settle(event);
        settlements.settle(event);
        settlements.settle(later);

        assertThat(db.sql("""
                SELECT actor, entity_type, outcome, reason_code, correlation_id FROM audit_log
                WHERE entity_id = ? AND action = 'APPLY_ANALYST_DECISION' ORDER BY id""").param(transfer)
                .query(Audit.class).list()).containsExactly(
                        new Audit(analyst.toString(), "TRANSFER", outcome, null, event.correlationId()),
                        new Audit(analyst.toString(), "TRANSFER", "REPLAYED", null, event.correlationId()),
                        new Audit(analyst.toString(), "TRANSFER", "IGNORED", null, later.correlationId()));
        if (resolution == Resolution.APPROVE) {
            assertPaidOnce(transfer);
        } else {
            assertReleasedOnce(transfer);
        }
    }

    @ParameterizedTest
    @EnumSource(Resolution.class)
    void fraudsDecisionAfterTheAnalystsChangesNothing(Resolution resolution) {
        UUID transfer = waiting("PENDING");
        settlements.settle(resolution(transfer, resolution));
        List<String> before = snapshot(transfer);

        for (Decision late : Decision.values()) {
            settlements.settle(fraud(transfer, late));
        }

        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(settlements(transfer)).containsExactly("IGNORED", "IGNORED", "IGNORED");
    }

    @ParameterizedTest
    @EnumSource(value = Decision.class, names = {"APPROVE", "BLOCK"})
    void aPaymentThatFraudFinishedNeverChanges(Decision fraud) {
        UUID transfer = waiting("PENDING");
        settlements.settle(fraud(transfer, fraud));
        List<String> before = snapshot(transfer);

        for (Resolution late : Resolution.values()) {
            settlements.settle(resolution(transfer, late));
        }

        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(analystDecisions(transfer)).containsExactly("IGNORED", "IGNORED");
    }

    /** Only a person may end the wait. */
    @Test
    void aSecondFraudDecisionDoesNotSettleAHeldPayment() {
        UUID transfer = waiting("IN_REVIEW");
        List<String> before = snapshot(transfer);

        for (Decision second : Decision.values()) {
            settlements.settle(fraud(transfer, second));
        }

        assertThat(status(transfer)).isEqualTo("IN_REVIEW");
        assertThat(snapshot(transfer)).isEqualTo(before);
        settlements.settle(resolution(transfer, Resolution.APPROVE));
        assertPaidOnce(transfer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void theSameEventAtTheSameMomentPaysOnce(String status) throws Exception {
        UUID transfer = waiting(status);

        together(Collections.nCopies(10, settling(resolution(transfer, Resolution.APPROVE))));

        assertPaidOnce(transfer);
        List<String> outcomes = analystDecisions(transfer);
        assertThat(outcomes).hasSize(10).startsWith("COMPLETED");
        assertThat(outcomes.subList(1, 10)).containsOnly("REPLAYED");
    }

    /** Fails if the status is read before the locks are held, because then both see an unfinished payment. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void ofApproveAndRejectAtTheSameMomentOnlyOneCounts(String status) throws Exception {
        for (int round = 0; round < 10; round++) {
            openTwoAccountsWithAnotherPaymentWaiting();
            UUID transfer = waiting(status);

            together(List.of(settling(resolution(transfer, Resolution.APPROVE)),
                    settling(resolution(transfer, Resolution.REJECT))));

            boolean paid = status(transfer).equals("COMPLETED");
            assertThat(analystDecisions(transfer)).containsExactly(paid ? "COMPLETED" : "REJECTED", "IGNORED");
            assertSettledOnce(transfer, paid);
        }
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, BLOCK", "APPROVE, REVIEW", "REJECT, APPROVE", "REJECT, REVIEW"})
    void ofTheAnalystAndFraudAtTheSameMomentOneFinishesThePayment(Resolution resolution, Decision fraud)
            throws Exception {
        for (int round = 0; round < 10; round++) {
            openTwoAccountsWithAnotherPaymentWaiting();
            UUID transfer = waiting("PENDING");

            together(List.of(settling(resolution(transfer, resolution)), settling(fraud(transfer, fraud))));

            boolean fraudFinished = analystDecisions(transfer).equals(List.of("IGNORED"));
            assertThat(fraudFinished && fraud == Decision.REVIEW).isFalse();
            boolean paid = fraudFinished ? fraud == Decision.APPROVE : resolution == Resolution.APPROVE;
            assertThat(status(transfer)).isEqualTo(paid ? "COMPLETED" : "REJECTED");
            assertSettledOnce(transfer, paid);
        }
    }

    /** Skipped as a repeat, the money would stay reserved forever without anyone noticing. */
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void refusesAnEventIdThatWasUsedBefore(String status) {
        UUID first = waiting("PENDING");
        FraudDecision usedByFraud = fraud(first, Decision.REVIEW);
        settlements.settle(usedByFraud);
        AnalystDecision usedByAnAnalyst = resolution(first, Resolution.REJECT);
        settlements.settle(usedByAnAnalyst);
        UUID second = waiting(status);

        for (UUID used : List.of(usedByFraud.eventId(), usedByAnAnalyst.eventId())) {
            assertRefusedAsReused(second, resolution(used, second, Resolution.APPROVE));
            assertRefusedAsReused(second, resolution(used, second, Resolution.REJECT));
        }

        settlements.settle(resolution(second, Resolution.APPROVE));
        assertPaidOnce(second);
    }

    /** Both topics share one table of handled events, so the ID of fraud's own REVIEW is no repeat for an analyst. */
    @Test
    void refusesTheEventIdOfTheReviewThatHeldThePayment() {
        UUID transfer = waiting("PENDING");
        FraudDecision review = fraud(transfer, Decision.REVIEW);
        settlements.settle(review);

        assertRefusedAsReused(transfer, resolution(review.eventId(), transfer, Resolution.APPROVE));

        settlements.settle(review);
        assertThat(settlements(transfer)).containsExactly("IN_REVIEW", "REPLAYED");
    }

    @Test
    void refusesAFraudDecisionWithTheEventIdOfAnAnalystsDecision() {
        AnalystDecision used = resolution(waiting("PENDING"), Resolution.REJECT);
        settlements.settle(used);
        UUID transfer = waiting("PENDING");

        assertRefusedAsReused(transfer, new FraudDecision(used.eventId(), UUID.randomUUID(), transfer, sender.id(),
                recipient.id(), used.amount(), Decision.APPROVE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "IN_REVIEW"})
    void refusesADecisionThatDoesNotMatchThePayment(String status) {
        UUID transfer = waiting(status);
        UUID other = openAccount("1000.00").id();
        UUID from = sender.id();
        UUID to = recipient.id();

        assertRefused(transfer, details(transfer, from, to, "100.01"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertRefused(transfer, details(transfer, from, other, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertRefused(transfer, details(transfer, other, to, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertRefused(transfer, details(transfer, to, from, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertRefused(transfer, details(transfer, from, UUID.randomUUID(), "100.00"), WrongEventReason.UNKNOWN_TRANSFER);
        assertRefused(transfer, details(UUID.randomUUID(), from, to, "100.00"), WrongEventReason.UNKNOWN_TRANSFER);
    }

    @ParameterizedTest
    @EnumSource(Resolution.class)
    void aFailedAuditEntryChangesNothing(Resolution resolution) {
        UUID transfer = waiting("IN_REVIEW");
        List<String> before = snapshot(transfer);
        AnalystDecision event = resolution(transfer, resolution);

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (entity_id <> '" + transfer + "') NOT VALID").update();
        try {
            assertThatThrownBy(() -> settlements.settle(event)).hasMessageContaining("violates check constraint");
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(processed(event)).isZero();
        settlements.settle(event);
        assertSettledOnce(transfer, resolution == Resolution.APPROVE);
    }

    /** Payments in all directions, with fraud and the analyst deciding about each one at the same moment. */
    @Test
    void moneyIsNeitherMadeNorLost() throws Exception {
        long seed = System.nanoTime();
        var random = new Random(seed);
        List<TestAccount> accounts = IntStream.range(0, 4).mapToObj(i -> openAccount("500.00")).toList();
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            int from = random.nextInt(4);
            TestAccount payer = accounts.get(from);
            TestAccount payee = accounts.get((from + 1 + random.nextInt(3)) % 4);
            var amount = new Money(BigDecimal.valueOf(1 + random.nextInt(1200), 2));
            UUID transfer = pending(payer, payee, amount.toString());
            calls.add(settling(new FraudDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, payer.id(), payee.id(),
                    amount, Decision.values()[random.nextInt(3)])));
            calls.add(settling(new AnalystDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, payer.id(),
                    payee.id(), amount, Resolution.values()[random.nextInt(2)], analyst)));
        }

        together(calls);

        assertThat(accounts).as("seed %d", seed).allSatisfy(account -> {
            assertThat(reserved(account)).isEqualTo("0.00");
            assertThat(balance(account)).isEqualTo(db.sql("""
                    SELECT (opening_balance + coalesce((SELECT sum(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END)
                    FROM ledger_entries WHERE account_id = a.id), 0))::text FROM accounts a WHERE id = ?""")
                    .param(account.id()).query(String.class).single());
        });
        assertThat(accounts.stream().map(account -> new BigDecimal(balance(account))).reduce(BigDecimal::add))
                .as("seed %d", seed).contains(new BigDecimal("2000.00"));
    }

    /** A payment of 100.00 that nobody has finished. */
    private UUID waiting(String status) {
        UUID transfer = pending(sender, recipient, "100.00");
        if (status.equals("IN_REVIEW")) {
            settlements.settle(fraud(transfer, Decision.REVIEW));
        }
        assertThat(status(transfer)).isEqualTo(status);
        return transfer;
    }

    private void assertRefusedAsReused(UUID transfer, TransferDecision event) {
        List<String> before = snapshot(transfer);
        assertThatThrownBy(() -> settlements.settle(event))
                .hasMessage("The event ID was already used for another decision")
                .isInstanceOfSatisfying(WrongEvent.class,
                        wrong -> assertThat(wrong.reason()).isEqualTo(WrongEventReason.EVENT_ID_REUSED));
        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(analystDecisions(transfer)).isEmpty();
    }

    private void assertRefused(UUID transfer, AnalystDecision event, WrongEventReason reason) {
        List<String> before = snapshot(transfer);
        // No IDs or amounts, because the listener logs this message.
        assertThatThrownBy(() -> settlements.settle(event)).isInstanceOfSatisfying(WrongEvent.class,
                wrong -> assertThat(wrong.reason()).isEqualTo(reason))
                .message().doesNotContainPattern("[0-9a-f]{8}-|[0-9][.][0-9]");
        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(analystDecisions(transfer)).isEmpty();
        assertThat(processed(event)).isZero();
    }

    private void assertSettledOnce(UUID transfer, boolean paid) {
        if (paid) {
            assertPaidOnce(transfer);
        } else {
            assertReleasedOnce(transfer);
        }
    }

    private void assertPaidOnce(UUID transfer) {
        assertThat(status(transfer)).isEqualTo("COMPLETED");
        assertMoney("900.00", "1100.00");
        assertThat(ledger(transfer)).containsExactly(
                "DEBIT " + sender.id() + " 100.00", "CREDIT " + recipient.id() + " 100.00");
    }

    private void assertReleasedOnce(UUID transfer) {
        assertThat(status(transfer)).isEqualTo("REJECTED");
        assertMoney("1000.00", "1000.00");
        assertThat(ledger(transfer)).isEmpty();
    }

    /** What the other payment reserved is always still there. */
    private void assertMoney(String senders, String recipients) {
        assertThat(balance(sender)).isEqualTo(senders);
        assertThat(reserved(sender)).isEqualTo("250.00");
        assertThat(balance(recipient)).isEqualTo(recipients);
        assertThat(reserved(recipient)).isEqualTo("0.00");
    }

    private List<String> snapshot(UUID transfer) {
        return List.of(status(transfer), balance(sender), reserved(sender), balance(recipient), reserved(recipient),
                ledger(transfer).toString());
    }

    private int processed(TransferDecision event) {
        return db.sql("SELECT count(*) FROM processed_events WHERE event_id = ?").param(event.eventId())
                .query(Integer.class).single();
    }

    private Callable<Boolean> settling(TransferDecision event) {
        return () -> {
            settlements.settle(event);
            return true;
        };
    }

    private FraudDecision fraud(UUID transfer, Decision decision) {
        return new FraudDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(), recipient.id(),
                new Money(new BigDecimal("100.00")), decision);
    }

    private AnalystDecision resolution(UUID transfer, Resolution resolution) {
        return resolution(UUID.randomUUID(), transfer, resolution);
    }

    private AnalystDecision resolution(UUID eventId, UUID transfer, Resolution resolution) {
        return new AnalystDecision(eventId, UUID.randomUUID(), transfer, sender.id(), recipient.id(),
                new Money(new BigDecimal("100.00")), resolution, analyst);
    }

    private AnalystDecision details(UUID transfer, UUID from, UUID to, String amount) {
        return new AnalystDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, from, to,
                new Money(new BigDecimal(amount)), Resolution.APPROVE, analyst);
    }
}
