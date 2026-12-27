package com.safesend.wallet.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.safesend.wallet.WalletTest;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class TransferApiTest extends WalletTest {

    @Test
    void acceptsAPaymentAndReservesTheMoney() {
        TestAccount sender = openAccount("10000.00");
        TestAccount recipient = openAccount("0.00");

        HttpResponse<String> response = pay(sender, recipient, "100.00", newKey());

        assertThat(response.statusCode()).isEqualTo(202);
        var transfer = json(response);
        assertThat(transfer.get("status").asString()).isEqualTo("PENDING");
        assertThat(transfer.get("amount").isString()).isTrue();
        assertThat(transfer.get("amount").asString()).isEqualTo("100.00");
        assertThat(transfer.get("recipientAccountNumber").asString()).isEqualTo("******" + recipient.number().substring(6));

        assertThat(json(get("/api/transfers/" + transfer.get("id").asString()))).isEqualTo(transfer);
        var account = json(get("/api/accounts/" + sender.id()));
        assertThat(account.get("balance").asString()).isEqualTo("10000.00");
        assertThat(account.get("reserved").asString()).isEqualTo("100.00");
        assertThat(account.get("available").asString()).isEqualTo("9900.00");
        assertThat(outboxPayloads(sender)).hasSize(1);
    }

    @Test
    void parallelPaymentsNeverOverspend() throws Exception {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");

        List<Integer> statuses = together(Collections.nCopies(50,
                () -> pay(sender, recipient, "100.00", newKey()).statusCode()));

        assertThat(Collections.frequency(statuses, 202)).isEqualTo(10);
        assertThat(Collections.frequency(statuses, 422)).isEqualTo(40);
        assertThat(reserved(sender)).isEqualTo("1000.00");
        assertThat(transfersOf(sender)).isEqualTo(10);
        assertThat(outboxPayloads(sender)).hasSize(10);
    }

    @Test
    void twoCustomersPayingEachOtherDoNotDeadlock() throws Exception {
        TestAccount one = openAccount("1000.00");
        TestAccount two = openAccount(UUID.randomUUID(), "1000.00");
        List<Callable<Integer>> calls = IntStream.range(0, 40).<Callable<Integer>>mapToObj(i -> i % 2 == 0
                ? () -> pay(one, two, "1.00", newKey()).statusCode()
                : () -> pay(two, one, "1.00", newKey()).statusCode()).toList();

        assertThat(together(calls)).containsOnly(202);
    }

    @Test
    void aFailurePartwayLeavesNothingBehind() {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();

        db.sql("ALTER TABLE outbox ADD CONSTRAINT broken CHECK (topic = 'none') NOT VALID").update();
        try {
            assertProblem(pay(sender, recipient, "100.00", key), 500);
        } finally {
            db.sql("ALTER TABLE outbox DROP CONSTRAINT broken").update();
        }

        assertThat(reserved(sender)).isEqualTo("0.00");
        assertThat(transfersOf(sender)).isZero();
        assertThat(outboxPayloads(sender)).isEmpty();
        assertThat(pay(sender, recipient, "100.00", key).statusCode()).isEqualTo(202);
    }

    @Test
    void logsAPaymentOnlyAfterItsCommit(CapturedOutput output) {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();

        assertProblem(payWhileCommitsFail(sender, recipient, key), 500);
        assertThat(output.getAll()).contains("INSERT is refused").doesNotContain("ACCEPTED");
        assertThat(transfersOf(sender)).isZero();
        assertThat(pay(sender, recipient, "100.00", key).statusCode()).isEqualTo(202);
        assertThat(output.getAll()).containsOnlyOnce("ACCEPTED");

        assertProblem(payWhileCommitsFail(sender, recipient, key), 500);
        assertThat(output.getAll()).doesNotContain("REPLAYED");
        assertThat(pay(sender, recipient, "100.00", key).statusCode()).isEqualTo(202);
        assertThat(output.getAll()).containsOnlyOnce("REPLAYED");
    }

    @Test
    void sameKeyAndDetailsIsOneTransfer() {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();

        HttpResponse<String> first = pay(sender, recipient, "100.00", key);
        HttpResponse<String> second = pay(sender, recipient, "100.00", key);

        assertThat(second.statusCode()).isEqualTo(202);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(reserved(sender)).isEqualTo("100.00");
        assertThat(outboxPayloads(sender)).hasSize(1);
    }

    @Test
    void sameKeyWithOtherDetailsIsRefused() {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();
        pay(sender, recipient, "100.00", key);

        assertProblem(pay(sender, recipient, "100.01", key), 409);
        assertProblem(pay(sender, openAccount("0.00"), "100.00", key), 409);
        assertProblem(post(body(sender.id(), "0000000000", "100.00"), key), 409);
        assertThat(reserved(sender)).isEqualTo("100.00");
    }

    @Test
    void theSameKeyBelongsToEachSenderSeparately() {
        TestAccount one = openAccount("10.00");
        TestAccount two = openAccount(UUID.randomUUID(), "10.00");
        String key = newKey();

        assertThat(pay(one, two, "1.00", key).statusCode()).isEqualTo(202);
        assertThat(pay(two, one, "1.00", key).statusCode()).isEqualTo(202);
    }

    @Test
    void identicalRequestsAtTheSameMomentAreOneTransfer() throws Exception {
        TestAccount sender = openAccount("1000.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();

        List<HttpResponse<String>> responses = together(Collections.nCopies(10,
                () -> pay(sender, recipient, "100.00", key)));

        assertThat(responses).extracting(HttpResponse::statusCode).containsOnly(202);
        assertThat(responses).extracting(HttpResponse::body).containsOnly(responses.getFirst().body());
        assertThat(transfersOf(sender)).isEqualTo(1);
        assertThat(reserved(sender)).isEqualTo("100.00");
        assertThat(outboxPayloads(sender)).hasSize(1);
    }

    @Test
    void aRefusedPaymentDoesNotUseUpItsKey() {
        TestAccount sender = openAccount("50.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();
        assertProblem(pay(sender, recipient, "100.00", key), 422);

        db.sql("UPDATE accounts SET balance = 100.00 WHERE id = ?").param(sender.id()).update();

        assertThat(pay(sender, recipient, "100.00", key).statusCode()).isEqualTo(202);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"0.00\"", "\"-1.00\"", "\"1.000\"", "\"1.0\"", "\"1\"", "\"1e3\"", "\"+1.00\"", "\"01.00\"",
            "\" 1.00\"", "\"1.00\\n\"", "\"10000000000000.00\"", "\"\"", "1.00", "1", "true", "null", "[\"1.00\"]"})
    void refusesAnInvalidAmount(String amount) {
        TestAccount sender = openAccount("1000.00");
        String body = body(sender.id(), openAccount("0.00").number(), "AMOUNT").replace("\"AMOUNT\"", amount);

        assertProblem(post(body, newKey()), 400);
        assertThat(reserved(sender)).isEqualTo("0.00");
    }

    /** The pattern is checked before Java makes a number from the text, which would take many seconds. */
    @Test
    void refusesAnAmountOfAMillionDigitsAtOnce() {
        String body = body(openAccount("1.00").id(), openAccount("0.00").number(), "7".repeat(1_000_000) + ".77");

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertProblem(post(body, newKey()), 400));
    }

    @Test
    void namesWhatIsWrongWithoutRepeatingIt() {
        TestAccount sender = openAccount("1000.00");
        String recipient = openAccount("0.00").number();
        String amountError = "amount must be above zero with two decimals, such as 100.00";

        HttpResponse<String> wrongAmount = post(body(sender.id(), recipient, "77.777"), newKey());
        assertProblem(wrongAmount, 400);
        assertThat(errors(wrongAmount)).containsExactly(amountError);

        HttpResponse<String> wrongKey = post(body(sender.id(), recipient, "1.00"), "not a key");
        assertProblem(wrongKey, 400);
        assertThat(errors(wrongKey)).singleElement().asString().startsWith("idempotencyKey must match");

        HttpResponse<String> bothWrong = post(body(sender.id(), recipient, "77.777"), "not a key");
        assertThat(errors(bothWrong)).hasSize(2).contains(amountError);
        assertThat(wrongAmount.body() + wrongKey.body() + bothWrong.body())
                .doesNotContain("77.777", "not a key", recipient);
    }

    @Test
    void refusesOtherInvalidInput() {
        TestAccount sender = openAccount("1000.00");
        String valid = body(sender.id(), openAccount("0.00").number(), "1.00");

        assertProblem(post(valid.replace("ZAR", "USD"), newKey()), 400);
        assertProblem(post(valid.replace("\"currency\"", "\"other\""), newKey()), 400);
        assertProblem(post(body(sender.id(), "123", "1.00"), newKey()), 400);
        assertProblem(post(valid.replace(sender.id().toString(), "x"), newKey()), 400);
        assertProblem(post("{", newKey()), 400);
        assertProblem(post(valid, "has a space"), 400);
        assertProblem(post(valid, "k".repeat(65)), 400);
        assertProblem(send(as(customerToken(customer), uri("/api/transfers")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(valid)).build()), 400);
        assertThat(transfersOf(sender)).isZero();
    }

    @Test
    void refusesUnknownAndIdenticalAccounts() {
        TestAccount sender = openAccount("1000.00");

        assertProblem(post(body(UUID.randomUUID(), sender.number(), "1.00"), newKey()), 404);
        assertProblem(post(body(sender.id(), "0000000000", "1.00"), newKey()), 404);
        assertProblem(pay(sender, sender, "1.00", newKey()), 422);
        assertProblem(get("/api/transfers/" + UUID.randomUUID()), 404);
        assertProblem(get("/api/accounts/" + UUID.randomUUID()), 404);
        assertProblem(get("/api/accounts/x"), 400);
        assertThat(reserved(sender)).isEqualTo("0.00");
    }

    @Test
    void neverShowsAFullAccountNumber(CapturedOutput output) {
        TestAccount sender = openAccount("100.00");
        TestAccount recipient = openAccount("0.00");
        String key = newKey();
        HttpResponse<String> accepted = pay(sender, recipient, "60.00", key);
        var responses = new StringBuilder(accepted.body())
                .append(pay(sender, recipient, "60.00", key).body())
                .append(pay(sender, recipient, "60.01", key).body())
                .append(pay(sender, recipient, "60.00", newKey()).body())
                .append(pay(sender, sender, "1.00", newKey()).body())
                .append(post(body(sender.id(), recipient.number(), "1.0"), newKey()).body())
                .append(post(body(sender.id(), recipient.number() + "9", "1.00"), newKey()).body())
                // An account number in the wrong field, which parsers like to repeat in their errors.
                .append(post(body(sender.id(), "1", "1.00").replace(sender.id().toString(), recipient.number()),
                        newKey()).body())
                .append(get("/api/transfers/" + json(accepted).get("id").asString()).body())
                .append(get("/api/accounts/" + sender.id()).body());
        // PostgreSQL repeats the whole account row when one of its rules is broken.
        db.sql("ALTER TABLE accounts ADD CONSTRAINT broken CHECK (reserved <= 60) NOT VALID").update();
        try {
            responses.append(pay(sender, recipient, "1.00", newKey()).body());
        } finally {
            db.sql("ALTER TABLE accounts DROP CONSTRAINT broken").update();
        }

        assertThat(output.getAll()).contains("violates check constraint");
        for (TestAccount account : List.of(sender, recipient)) {
            assertThat(responses.toString()).doesNotContain(account.number());
            assertThat(output.getAll()).doesNotContain(account.number());
        }
    }

    @Test
    void aWrongIdInTheAddressIsNotRepeated(CapturedOutput output) {
        String number = openAccount("100.00").number();

        for (String path : List.of("/api/accounts/", "/api/transfers/")) {
            HttpResponse<String> response = get(path + number);

            assertProblem(response, 400);
            assertThat(json(response).get("detail").asString()).isEqualTo("The ID in the address must be a UUID");
            assertThat(response.body()).doesNotContain(number);
        }
        assertThat(output.getAll()).doesNotContain(number);
    }

    @Test
    void servesVersionOneAndRefusesUnknownVersions() {
        TestAccount sender = openAccount("10.00");
        String body = body(sender.id(), openAccount("0.00").number(), "1.00");

        assertThat(postWithVersion("1", body).statusCode()).isEqualTo(202);
        assertThat(post(body, newKey()).statusCode()).as("no version means 1").isEqualTo(202);
        assertProblem(postWithVersion("2", body), 400);
        assertProblem(postWithVersion("x", body), 400);
        assertThat(transfersOf(sender)).isEqualTo(2);
    }

    private HttpResponse<String> postWithVersion(String version, String body) {
        return send(as(customerToken(customer), uri("/api/transfers")).header("Content-Type", "application/json")
                .header("API-Version", version).header("Idempotency-Key", newKey())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    /** Every statement succeeds. The deferred trigger refuses only when the transaction commits. */
    private HttpResponse<String> payWhileCommitsFail(TestAccount sender, TestAccount recipient, String key) {
        db.sql("""
                CREATE CONSTRAINT TRIGGER broken AFTER INSERT ON audit_log DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION refuse_change()""").update();
        try {
            return pay(sender, recipient, "100.00", key);
        } finally {
            db.sql("DROP TRIGGER broken ON audit_log").update();
        }
    }

    private static List<String> errors(HttpResponse<String> response) {
        return json(response).path("errors").valueStream().map(JsonNode::asString).toList();
    }

    private static void assertProblem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(json(response).get("status").asInt()).isEqualTo(status);
    }
}
