package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.wallet.WalletTest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.support.TransactionTemplate;

/** The customer who is logged in is the stranger here. The victim is someone else. */
@ExtendWith(OutputCaptureExtension.class)
class OwnershipTest extends WalletTest {

    private record Audit(String actor, String action, String entityType, String outcome, String reasonCode) { }

    @Autowired
    private TransactionTemplate transaction;

    private TestAccount victim;
    private TestAccount mine;

    @BeforeEach
    void openTheAccountsOfTwoCustomers() {
        victim = openAccount(UUID.randomUUID(), "1000.00");
        mine = openAccount("1000.00");
    }

    @Test
    void payingFromSomeoneElsesAccountLooksLikeAnUnknownAccount() {
        UUID unknown = UUID.randomUUID();
        String key = newKey();

        HttpResponse<String> refused = post(body(victim.id(), mine.number(), "10.00"), key);

        assertSameAnswer(refused, victim.id(), post(body(unknown, mine.number(), "10.00"), key), unknown);
        assertThat(reserved(victim)).isEqualTo("0.00");
        assertThat(transfersOf(victim)).isZero();
        assertThat(outboxPayloads(victim)).isEmpty();
        assertThat(audited(victim.id())).containsExactly(
                new Audit(customer.toString(), "REQUEST_TRANSFER", "ACCOUNT", "REFUSED", "NOT_OWNER"));
        assertThat(audited(unknown)).containsExactly(
                new Audit(customer.toString(), "REQUEST_TRANSFER", "ACCOUNT", "REFUSED", "SENDER_NOT_FOUND"));
        assertThat(pay(victim, mine, "10.00", key).statusCode()).as("the key is still free").isEqualTo(202);
    }

    /** Every other refusal would tell a stranger something about the account or its payments. */
    @Test
    void aStrangerLearnsNothingAboutPaymentsKeysOrBalances() {
        String usedKey = newKey();
        assertThat(pay(victim, mine, "10.00", usedKey).statusCode()).isEqualTo(202);
        UUID unknown = UUID.randomUUID();
        HttpResponse<String> notFound = post(body(unknown, mine.number(), "10.00"), newKey());

        for (HttpResponse<String> answer : List.of(
                post(body(victim.id(), mine.number(), "10.00"), usedKey),
                post(body(victim.id(), mine.number(), "11.00"), usedKey),
                post(body(victim.id(), mine.number(), "9999.00"), newKey()),
                post(body(victim.id(), victim.number(), "10.00"), newKey()),
                post(body(victim.id(), "0000000000", "10.00"), newKey()))) {
            assertSameAnswer(answer, victim.id(), notFound, unknown);
        }
        assertThat(reserved(victim)).isEqualTo("10.00");
        assertThat(transfersOf(victim)).isEqualTo(1);
    }

    /** With the owner checked only after locking, this would wait until the victim's payment is finished. */
    @Test
    void aStrangerNeitherLocksNorWaitsForSomeoneElsesAccount() {
        transaction.executeWithoutResult(status -> {
            db.sql("SELECT id FROM accounts WHERE id = ? FOR UPDATE").param(victim.id()).query(UUID.class).single();

            HttpResponse<String> refused = CompletableFuture
                    .supplyAsync(() -> post(body(victim.id(), mine.number(), "10.00"), newKey()))
                    .orTimeout(Duration.ofSeconds(10).toSeconds(), TimeUnit.SECONDS).join();

            assertThat(refused.statusCode()).isEqualTo(404);
        });
    }

    @Test
    void readingSomeoneElsesAccountLooksLikeAnUnknownAccount(CapturedOutput output) {
        UUID unknown = UUID.randomUUID();

        HttpResponse<String> refused = get("/api/accounts/" + victim.id());

        assertSameAnswer(refused, victim.id(), get("/api/accounts/" + unknown), unknown);
        assertThat(audited(victim.id())).containsExactly(
                new Audit(customer.toString(), "READ_ACCOUNT", "ACCOUNT", "REFUSED", "NOT_OWNER"));
        assertThat(audited(unknown)).isEmpty();
        assertThat(output.getAll()).doesNotContain(victim.number());
    }

    @Test
    void readingSomeoneElsesTransferLooksLikeAnUnknownTransfer() {
        UUID transfer = pending(victim, openAccount(UUID.randomUUID(), "0.00"), "10.00");
        UUID unknown = UUID.randomUUID();

        HttpResponse<String> refused = get("/api/transfers/" + transfer);

        assertSameAnswer(refused, transfer, get("/api/transfers/" + unknown), unknown);
        assertThat(audited(transfer)).containsExactly(
                new Audit(victim.owner().toString(), "REQUEST_TRANSFER", "TRANSFER", "ACCEPTED", null),
                new Audit(customer.toString(), "READ_TRANSFER", "TRANSFER", "REFUSED", "NOT_OWNER"));
        assertThat(audited(unknown)).isEmpty();
    }

    @Test
    void onlyTheSenderReadsATransferAndNotItsRecipient() {
        UUID transfer = pending(victim, mine, "10.00");

        assertThat(get("/api/transfers/" + transfer).statusCode()).isEqualTo(404);
        assertThat(get("/api/transfers/" + transfer, customerToken(victim.owner())).statusCode()).isEqualTo(200);
    }

    @Test
    void readingYourOwnIsNotRecorded() {
        UUID transfer = pending(mine, victim, "10.00");

        assertThat(get("/api/accounts/" + mine.id()).statusCode()).isEqualTo(200);
        assertThat(get("/api/transfers/" + transfer).statusCode()).isEqualTo(200);

        assertThat(audited(mine.id())).isEmpty();
        assertThat(audited(transfer)).extracting(Audit::outcome).containsExactly("ACCEPTED");
    }

    @Test
    void givesNoRefusalThatItCannotRecord() {
        UUID transfer = pending(victim, mine, "10.00");

        db.sql("ALTER TABLE audit_log ADD CONSTRAINT broken CHECK (reason_code <> 'NOT_OWNER') NOT VALID").update();
        try {
            for (HttpResponse<String> response : List.of(get("/api/accounts/" + victim.id()),
                    get("/api/transfers/" + transfer), post(body(victim.id(), mine.number(), "10.00"), newKey()))) {
                assertThat(response.statusCode()).isEqualTo(500);
                assertThat(response.body()).doesNotContain("balance", "amount");
            }
        } finally {
            db.sql("ALTER TABLE audit_log DROP CONSTRAINT broken").update();
        }

        assertThat(transfersOf(victim)).isEqualTo(1);
    }

    /** The only difference allowed is the ID that the caller sent, and the time. */
    private static void assertSameAnswer(HttpResponse<String> one, UUID id, HttpResponse<String> other, UUID otherId) {
        assertThat(one.statusCode()).isEqualTo(404).isEqualTo(other.statusCode());
        assertThat(one.body().replace(id.toString(), "ID")).isEqualTo(other.body().replace(otherId.toString(), "ID"))
                .doesNotContain("NOT_OWNER");
        assertThat(headers(one)).isEqualTo(headers(other));
    }

    private static Map<String, List<String>> headers(HttpResponse<String> response) {
        var headers = new TreeMap<>(response.headers().map());
        headers.remove("date");
        return headers;
    }

    private List<Audit> audited(UUID entityId) {
        return db.sql("SELECT actor, action, entity_type, outcome, reason_code FROM audit_log WHERE entity_id = ? ORDER BY id")
                .param(entityId).query(Audit.class).list();
    }
}
