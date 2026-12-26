package com.safesend.wallet.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.wallet.WalletTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AuditLogTest extends WalletTest {

    private record Entry(String actor, String action, String entityType, String outcome, String reasonCode,
            UUID correlationId) { }

    @Test
    void recordsAnAcceptedPaymentAndItsReplay() {
        TestAccount sender = openAccount("100.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();
        UUID transferId = UUID.fromString(json(pay(sender, recipient, "10.00", key)).get("id").asString());
        pay(sender, recipient, "10.00", key);

        List<Entry> entries = entriesFor(transferId);

        assertThat(entries).extracting(Entry::outcome).containsExactly("ACCEPTED", "REPLAYED");
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.actor()).isEqualTo(customer.toString());
            assertThat(entry.action()).isEqualTo("REQUEST_TRANSFER");
            assertThat(entry.entityType()).isEqualTo("TRANSFER");
            assertThat(entry.reasonCode()).isNull();
        });
        assertThat(JSON.readTree(outboxPayloads(sender).getFirst()).get("correlationId").asString())
                .isEqualTo(entries.getFirst().correlationId().toString());
    }

    @Test
    void recordsEachRefusalOnceAndKeepsIt() {
        TestAccount sender = openAccount("100.00");
        TestAccount recipient = openAccount("0.00");
        UUID unknown = UUID.randomUUID();
        String key = newKey();
        pay(sender, recipient, "10.00", key);

        pay(sender, recipient, "1000.00", newKey());
        pay(sender, recipient, "11.00", key);
        pay(sender, sender, "1.00", newKey());
        post(body(sender.id(), "0000000000", "1.00"), newKey());
        post(body(unknown, recipient.number(), "1.00"), newKey());

        assertThat(entriesFor(sender.id())).extracting(Entry::reasonCode).containsExactly(
                "INSUFFICIENT_FUNDS", "IDEMPOTENCY_KEY_REUSED", "SAME_ACCOUNT", "RECIPIENT_NOT_FOUND");
        assertThat(entriesFor(unknown)).extracting(Entry::reasonCode).containsExactly("SENDER_NOT_FOUND");
        assertThat(entriesFor(sender.id())).allSatisfy(entry -> {
            assertThat(entry.outcome()).isEqualTo("REFUSED");
            assertThat(entry.entityType()).isEqualTo("ACCOUNT");
            assertThat(entry.actor()).isEqualTo(customer.toString());
        });
    }

    @Test
    void doesNotRecordMalformedInputOrReads() {
        TestAccount sender = openAccount("100.00");
        post(body(sender.id(), openAccount("0.00").number(), "1.0"), newKey());
        get("/api/accounts/" + sender.id());

        assertThat(entriesFor(sender.id())).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"ACCEPTED, 10.00", "REFUSED, 1000.00"})
    void givesNoAnswerThatItCannotRecord(String outcome, String amount) {
        TestAccount sender = openAccount("100.00");
        TestAccount recipient = openAccount("0.00");

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (outcome <> '" + outcome + "') NOT VALID").update();
        try {
            assertThat(pay(sender, recipient, amount, newKey()).statusCode()).isEqualTo(500);
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(transfersOf(sender)).isZero();
        assertThat(outboxPayloads(sender)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log", "TRUNCATE audit_log",
            "UPDATE ledger_entries SET amount = 1", "DELETE FROM ledger_entries", "TRUNCATE ledger_entries"})
    void historyCannotBeChanged(String change) {
        assertThatThrownBy(() -> db.sql(change).update()).hasMessageContaining("insert-only");
    }

    private List<Entry> entriesFor(UUID entityId) {
        return db.sql("""
                SELECT actor, action, entity_type, outcome, reason_code, correlation_id
                FROM audit_log WHERE entity_id = ? ORDER BY id""").param(entityId).query(Entry.class).list();
    }
}
