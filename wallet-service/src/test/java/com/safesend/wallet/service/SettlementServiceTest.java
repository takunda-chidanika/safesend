package com.safesend.wallet.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.wallet.WalletTest;
import com.safesend.wallet.domain.FraudDecision;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.Decision;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class SettlementServiceTest extends WalletTest {

    private record Audit(String actor, String entityType, String outcome, String reasonCode, UUID correlationId) { }

    @Autowired
    private SettlementService settlements;

    private TestAccount sender;
    private TestAccount recipient;

    @BeforeEach
    void openTwoAccounts() {
        sender = openAccount("1000.00");
        recipient = openAccount(UUID.randomUUID(), "1000.00");
    }

    @Test
    void approvalMovesTheMoney() {
        UUID transfer = pending(sender, recipient, "100.00");

        settlements.settle(decision(transfer, Decision.APPROVE, "100.00"));

        assertMoney(sender, "900.00", "0.00");
        assertMoney(recipient, "1100.00", "0.00");
        assertThat(status(transfer)).isEqualTo("COMPLETED");
        assertThat(ledger(transfer)).containsExactly(
                "DEBIT " + sender.id() + " 100.00", "CREDIT " + recipient.id() + " 100.00");
    }

    @Test
    void blockMakesTheFullAmountAvailableAgain() {
        UUID transfer = pending(sender, recipient, "1000.00");

        settlements.settle(decision(transfer, Decision.BLOCK, "1000.00"));

        assertMoney(sender, "1000.00", "0.00");
        assertMoney(recipient, "1000.00", "0.00");
        assertThat(status(transfer)).isEqualTo("REJECTED");
        assertThat(ledger(transfer)).isEmpty();
        assertThat(pay(sender, recipient, "1000.00", newKey()).statusCode()).isEqualTo(202);
    }

    @Test
    void reviewKeepsTheMoneyReserved() {
        UUID transfer = pending(sender, recipient, "100.00");

        settlements.settle(decision(transfer, Decision.REVIEW, "100.00"));

        assertMoney(sender, "1000.00", "100.00");
        assertMoney(recipient, "1000.00", "0.00");
        assertThat(status(transfer)).isEqualTo("IN_REVIEW");
        assertThat(ledger(transfer)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"APPROVE, COMPLETED", "BLOCK, REJECTED", "REVIEW, IN_REVIEW"})
    void recordsWhoDecidedWhatAndItsRepeat(Decision decision, String outcome) {
        UUID transfer = pending(sender, recipient, "100.00");
        FraudDecision event = decision(transfer, decision, "100.00");

        settlements.settle(event);
        settlements.settle(event);

        assertThat(db.sql("""
                SELECT actor, entity_type, outcome, reason_code, correlation_id FROM audit_log
                WHERE entity_id = ? AND action = 'APPLY_FRAUD_DECISION' ORDER BY id""").param(transfer)
                .query(Audit.class).list()).containsExactly(
                        new Audit("fraud-service", "TRANSFER", outcome, null, event.correlationId()),
                        new Audit("fraud-service", "TRANSFER", "REPLAYED", null, event.correlationId()));
    }

    @Test
    void theSameEventTwicePaysOnce() {
        UUID transfer = pending(sender, recipient, "100.00");
        FraudDecision event = decision(transfer, Decision.APPROVE, "100.00");

        settlements.settle(event);
        settlements.settle(event);

        assertPaidOnce(transfer);
        assertThat(settlements(transfer)).containsExactly("COMPLETED", "REPLAYED");
    }

    @Test
    void theSameEventAtTheSameMomentPaysOnce() throws Exception {
        UUID transfer = pending(sender, recipient, "100.00");
        FraudDecision event = decision(transfer, Decision.APPROVE, "100.00");

        together(Collections.nCopies(10, settling(event)));

        assertPaidOnce(transfer);
        List<String> outcomes = settlements(transfer);
        assertThat(outcomes).hasSize(10).startsWith("COMPLETED");
        assertThat(outcomes.subList(1, 10)).containsOnly("REPLAYED");
    }

    /** Fails if the status is read before the locks are held, because then both see PENDING. */
    @Test
    void ofTwoDecisionsAtTheSameMomentOnlyOneCounts() throws Exception {
        for (int round = 0; round < 10; round++) {
            TestAccount from = openAccount("1000.00");
            TestAccount to = openAccount("0.00");
            UUID transfer = pending(from, to, "100.00");
            // The second reservation would hide a double release, which otherwise breaks a database rule.
            pending(from, to, "100.00");

            together(List.of(settling(decision(transfer, from, to, Decision.APPROVE, "100.00")),
                    settling(decision(transfer, from, to, Decision.BLOCK, "100.00"))));

            boolean paid = status(transfer).equals("COMPLETED");
            assertThat(settlements(transfer)).containsExactly(paid ? "COMPLETED" : "REJECTED", "IGNORED");
            assertMoney(from, paid ? "900.00" : "1000.00", "100.00");
            assertMoney(to, paid ? "100.00" : "0.00", "0.00");
        }
    }

    @Test
    void paymentsInBothDirectionsSettleWithoutADeadlock() throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            TestAccount from = i % 2 == 0 ? sender : recipient;
            TestAccount to = i % 2 == 0 ? recipient : sender;
            calls.add(settling(decision(pending(from, to, "1.00"), from, to, Decision.APPROVE, "1.00")));
        }

        together(calls);

        assertMoney(sender, "1000.00", "0.00");
        assertMoney(recipient, "1000.00", "0.00");
    }

    @Test
    void moneyIsNeitherMadeNorLost() throws Exception {
        long seed = System.nanoTime();
        var random = new Random(seed);
        List<TestAccount> accounts = IntStream.range(0, 4).mapToObj(i -> openAccount("500.00")).toList();
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            int from = random.nextInt(4);
            TestAccount payer = accounts.get(from);
            TestAccount payee = accounts.get((from + 1 + random.nextInt(3)) % 4);
            String amount = BigDecimal.valueOf(1 + random.nextInt(2500), 2).toPlainString();
            Decision decision = Decision.values()[random.nextInt(3)];
            calls.add(settling(decision(pending(payer, payee, amount), payer, payee, decision, amount)));
        }

        together(calls);

        assertThat(accounts).as("seed %d", seed).allSatisfy(account -> {
            assertThat(balance(account)).isEqualTo(text("""
                    SELECT (opening_balance + coalesce((SELECT sum(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END)
                    FROM ledger_entries WHERE account_id = a.id), 0))::text FROM accounts a WHERE id = ?""", account));
            assertThat(reserved(account)).isEqualTo(text("""
                    SELECT coalesce(sum(amount), 0.00)::text FROM transfers
                    WHERE status = 'IN_REVIEW' AND sender_account_id = ?""", account));
        });
        assertThat(accounts.stream().map(account -> new BigDecimal(balance(account))).reduce(BigDecimal::add))
                .as("seed %d", seed).contains(new BigDecimal("2000.00"));
    }

    @Test
    void aFailedAuditEntryMovesNoMoney() {
        UUID transfer = pending(sender, recipient, "100.00");
        FraudDecision event = decision(transfer, Decision.APPROVE, "100.00");

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (entity_id <> '" + transfer + "') NOT VALID").update();
        try {
            assertThatThrownBy(() -> settlements.settle(event)).hasMessageContaining("violates check constraint");
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertNothingHappened(transfer, event);
        settlements.settle(event);
        assertPaidOnce(transfer);
        assertThat(settlements(transfer)).containsExactly("COMPLETED");
    }

    /** Every statement succeeds. The deferred trigger refuses only when the transaction commits. */
    @Test
    void aFailedCommitMovesNoMoneyAndLogsNoResult(CapturedOutput output) {
        UUID transfer = pending(sender, recipient, "100.00");
        FraudDecision event = decision(transfer, Decision.APPROVE, "100.00");

        db.sql("""
                CREATE CONSTRAINT TRIGGER broken AFTER INSERT ON audit_log DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW WHEN (NEW.entity_id = '%s') EXECUTE FUNCTION refuse_change()""".formatted(transfer)).update();
        try {
            assertThatThrownBy(() -> settlements.settle(event)).hasStackTraceContaining("INSERT is refused");
        } finally {
            db.sql("DROP TRIGGER broken ON audit_log").update();
        }

        assertNothingHappened(transfer, event);
        assertThat(output.getAll()).doesNotContain(transfer + " COMPLETED");
        settlements.settle(event);
        assertPaidOnce(transfer);
        assertThat(output.getAll()).containsOnlyOnce(transfer + " COMPLETED");
    }

    @ParameterizedTest
    @EnumSource(Decision.class)
    void aLaterDecisionChangesNothing(Decision first) {
        UUID transfer = pending(sender, recipient, "100.00");
        settlements.settle(decision(transfer, first, "100.00"));
        List<String> before = snapshot(transfer);

        FraudDecision late = null;
        for (Decision second : Decision.values()) {
            late = decision(transfer, second, "100.00");
            settlements.settle(late);
        }
        settlements.settle(late);

        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(settlements(transfer).subList(1, 5)).containsExactly("IGNORED", "IGNORED", "IGNORED", "REPLAYED");
    }

    @Test
    void newPaymentsDuringSettlingNeverOverspend() throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(settling(decision(pending(sender, recipient, "100.00"),
                    i % 2 == 0 ? Decision.APPROVE : Decision.BLOCK, "100.00")));
        }
        for (int i = 0; i < 30; i++) {
            calls.add(() -> pay(sender, recipient, "100.00", newKey()).statusCode() == 202);
        }

        List<Boolean> results = together(calls);

        long accepted = results.subList(10, 40).stream().filter(paid -> paid).count();
        assertThat(accepted).isLessThanOrEqualTo(5);
        assertMoney(sender, "500.00", BigDecimal.valueOf(accepted * 100).setScale(2).toPlainString());
        assertMoney(recipient, "1500.00", "0.00");
    }

    @Test
    void refusesADecisionThatDoesNotMatchThePayment() {
        UUID transfer = pending(sender, recipient, "100.00");
        TestAccount other = openAccount("1000.00");

        assertWrong(transfer, decision(transfer, Decision.APPROVE, "100.01"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertWrong(transfer, decision(transfer, sender, other, Decision.APPROVE, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertWrong(transfer, decision(transfer, other, recipient, Decision.APPROVE, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertWrong(transfer, decision(transfer, recipient, sender, Decision.APPROVE, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertWrong(transfer, decision(transfer, sender, sender, Decision.APPROVE, "100.00"), WrongEventReason.DETAILS_DO_NOT_MATCH);
        assertWrong(transfer, new FraudDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, sender.id(),
                UUID.randomUUID(), new Money(new BigDecimal("100.00")), Decision.APPROVE), WrongEventReason.UNKNOWN_TRANSFER);
        assertWrong(transfer, decision(UUID.randomUUID(), Decision.APPROVE, "100.00"), WrongEventReason.UNKNOWN_TRANSFER);
    }

    /** Skipped as a repeat, the second payment would stay reserved forever without anyone noticing. */
    @Test
    void refusesAnEventIdThatWasUsedForAnotherPayment() {
        UUID first = pending(sender, recipient, "100.00");
        UUID second = pending(sender, recipient, "100.00");
        FraudDecision used = decision(first, Decision.APPROVE, "100.00");
        settlements.settle(used);
        List<String> before = snapshot(second);

        assertThatThrownBy(() -> settlements.settle(new FraudDecision(used.eventId(), UUID.randomUUID(), second,
                sender.id(), recipient.id(), used.amount(), Decision.APPROVE)))
                .isInstanceOfSatisfying(WrongEvent.class,
                        wrong -> assertThat(wrong.reason()).isEqualTo(WrongEventReason.EVENT_ID_REUSED))
                .message().doesNotContainPattern("[0-9a-f]{8}-|[0-9][.][0-9]");

        assertThat(status(second)).isEqualTo("PENDING");
        assertThat(snapshot(second)).isEqualTo(before);
        assertThat(settlements(second)).isEmpty();
        assertThat(settlements(first)).containsExactly("COMPLETED");
    }

    /** The event is right, and can be applied once the recipient has spent something. So it must not be set aside. */
    @Test
    void movesNothingIfTheRecipientsBalanceWouldBeTooLarge() {
        TestAccount full = openAccount("9999999999999.99");
        UUID transfer = pending(sender, full, "0.01");

        assertRefused(transfer, decision(transfer, sender, full, Decision.APPROVE, "0.01"));
        assertThatThrownBy(() -> settlements.settle(decision(transfer, sender, full, Decision.APPROVE, "0.01")))
                .isNotInstanceOf(WrongEvent.class);

        assertMoney(sender, "1000.00", "0.01");
        assertMoney(full, "9999999999999.99", "0.00");
    }

    private void assertWrong(UUID transfer, FraudDecision event, WrongEventReason reason) {
        assertRefused(transfer, event);
        assertThatThrownBy(() -> settlements.settle(event)).isInstanceOfSatisfying(WrongEvent.class,
                wrong -> assertThat(wrong.reason()).isEqualTo(reason));
    }

    private void assertRefused(UUID transfer, FraudDecision event) {
        List<String> before = snapshot(transfer);
        // No IDs or amounts, because the listener logs this message.
        assertThatThrownBy(() -> settlements.settle(event)).message().doesNotContainPattern("[0-9a-f]{8}-|[0-9][.][0-9]");
        assertThat(snapshot(transfer)).isEqualTo(before);
        assertThat(settlements(transfer)).isEmpty();
        assertThat(processed(event)).isZero();
    }

    private void assertNothingHappened(UUID transfer, FraudDecision event) {
        assertMoney(sender, "1000.00", "100.00");
        assertMoney(recipient, "1000.00", "0.00");
        assertThat(status(transfer)).isEqualTo("PENDING");
        assertThat(ledger(transfer)).isEmpty();
        assertThat(settlements(transfer)).isEmpty();
        assertThat(processed(event)).isZero();
    }

    private void assertPaidOnce(UUID transfer) {
        assertMoney(sender, "900.00", "0.00");
        assertMoney(recipient, "1100.00", "0.00");
        assertThat(ledger(transfer)).hasSize(2);
    }

    private void assertMoney(TestAccount account, String balance, String reserved) {
        assertThat(balance(account)).isEqualTo(balance);
        assertThat(reserved(account)).isEqualTo(reserved);
    }

    private List<String> snapshot(UUID transfer) {
        return List.of(status(transfer), balance(sender), reserved(sender), balance(recipient), reserved(recipient),
                ledger(transfer).toString());
    }

    private int processed(FraudDecision event) {
        return db.sql("SELECT count(*) FROM processed_events WHERE event_id = ?").param(event.eventId())
                .query(Integer.class).single();
    }

    private String text(String sql, TestAccount account) {
        return db.sql(sql).param(account.id()).query(String.class).single();
    }

    private Callable<Boolean> settling(FraudDecision event) {
        return () -> {
            settlements.settle(event);
            return true;
        };
    }

    private FraudDecision decision(UUID transfer, Decision decision, String amount) {
        return decision(transfer, sender, recipient, decision, amount);
    }

    private static FraudDecision decision(UUID transfer, TestAccount from, TestAccount to, Decision decision,
            String amount) {
        return new FraudDecision(UUID.randomUUID(), UUID.randomUUID(), transfer, from.id(), to.id(),
                new Money(new BigDecimal(amount)), decision);
    }
}
