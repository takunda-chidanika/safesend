package com.safesend.cases.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.CaseTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class CaseApiTest extends CaseTest {

    private static final String LIST = "/api/cases?status=OPEN";

    /** The list shows every open case, so those of other tests would be in it. */
    @BeforeEach
    void startWithoutCases() {
        db.sql("WITH notes AS (DELETE FROM case_notes) DELETE FROM cases").update();
    }

    @Test
    void listsTheOldestFirstAndSaysWhenThereAreMoreThanAHundred() {
        var oldestFirst = new ArrayList<String>();
        // Saved in the opposite order, so that the order of saving cannot pass for the order of the list.
        for (int daysAgo = 1; daysAgo <= 100; daysAgo++) {
            oldestFirst.add(0, insertCase("5000.00", daysAgo).toString());
        }
        JsonNode exactlyFull = json(get(LIST));
        assertThat(exactlyFull.get("cases").findValuesAsString("id")).isEqualTo(oldestFirst);
        assertThat(exactlyFull.get("hasMore").asBoolean()).isFalse();

        insertCase("5000.00", 0);
        String older = insertCase("5000.00", 101).toString();
        JsonNode tooMany = json(get(LIST));

        assertThat(tooMany.get("cases").findValuesAsString("id")).hasSize(100).startsWith(older)
                .endsWith(oldestFirst.get(98)).doesNotContain(oldestFirst.get(99));
        assertThat(tooMany.get("hasMore").asBoolean()).isTrue();
    }

    @Test
    void theListShowsNoAccountOrTransferAndIsNotRecorded() {
        UUID opened = insertCase("5000.00", 0);

        HttpResponse<String> response = get(LIST);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode line = json(response).at("/cases/0");
        assertThat(line.propertyNames()).containsExactlyInAnyOrder("id", "amount", "currency", "score", "reasons",
                "status", "heldSince", "openedAt");
        assertThat(line.get("id").asString()).isEqualTo(opened.toString());
        assertThat(auditedBy(analyst)).isEmpty();
    }

    @Test
    void anEmptyListIsNoError() {
        assertThat(get(LIST).body()).isEqualTo("{\"cases\":[],\"hasMore\":false}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"?status=CLOSED1000000001", "?status=open", "?status=0", "?status=", "?status=OPEN,OPEN", "?status=OPEN&status=OPEN",
            "?status=APPROVED", "",
            "?state=OPEN"})
    void refusesAnyOtherStatus(String query, CapturedOutput output) {
        assertProblem(get("/api/cases" + query), 400);
        assertThat(get("/api/cases" + query).body()).doesNotContain("1000000001");
        assertThat(output.getAll()).doesNotContain("1000000001");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "5000.00", "9999999999999.99"})
    void showsOneCaseWithAllDetailsAndExactMoney(String amount) {
        UUID opened = insertCase(amount, 0);

        HttpResponse<String> response = get("/api/cases/" + opened);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode shown = json(response);
        assertThat(shown.propertyNames()).containsExactlyInAnyOrder("id", "transferId", "senderAccountId",
                "recipientAccountId", "amount", "currency", "score", "reasons", "decidedBy", "status", "heldSince",
                "openedAt", "resolvedAt", "resolvedBy", "note", "summary");
        assertThat(shown.get("amount").isString()).isTrue();
        assertThat(shown.get("amount").asString()).isEqualTo(amount);
        assertThat(json(get(LIST)).at("/cases/0/amount").asString()).isEqualTo(amount);
        assertThat(shown.get("score").asInt()).isEqualTo(50);
        assertThat(shown.get("reasons").valueStream().map(JsonNode::asString))
                .containsExactly("AMOUNT_UNUSUAL", "NEW_RECIPIENT");
        assertThat(shown.get("decidedBy").asString()).isEqualTo("NEW");
        assertThat(shown.get("status").asString()).isEqualTo("OPEN");
    }

    @Test
    void recordsWhoReadWhichCase() {
        UUID opened = insertCase("5000.00", 0);
        get("/api/cases/" + opened);
        get("/api/cases/" + opened);

        var entry = new Audit(analyst.toString(), "READ_CASE", "CASE", opened, "ALLOWED", null);
        assertThat(auditedBy(analyst)).containsExactly(entry, entry);
        assertThat(db.sql("""
                SELECT count(*) FROM audit_log JOIN cases ON cases.correlation_id = audit_log.correlation_id
                WHERE cases.id = ?""").param(opened).query(Integer.class).single()).isEqualTo(2);
    }

    /** Spring also answers HEAD here. It says whether the case exists, so it needs a login and an entry as well. */
    @Test
    void recordsAReadingThatAsksOnlyForTheHeaders() {
        UUID opened = insertCase("5000.00", 0);
        URI address = uri("/api/cases/" + opened);

        assertThat(send(HttpRequest.newBuilder(address).method("HEAD", BodyPublishers.noBody()).build()).statusCode()).isEqualTo(401);
        assertThat(auditedBy(analyst)).isEmpty();
        assertThat(send(as(analystToken(), address).method("HEAD", BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        assertThat(auditedBy(analyst)).extracting(Audit::outcome).containsExactly("ALLOWED");
    }

    @Test
    void recordsAnUnknownCase() {
        UUID unknown = UUID.randomUUID();

        assertProblem(get("/api/cases/" + unknown), 404);

        assertThat(auditedBy(analyst)).containsExactly(
                new Audit(analyst.toString(), "READ_CASE", "CASE", unknown, "REFUSED", "CASE_NOT_FOUND"));
    }

    @Test
    void doesNotShowACaseWhenTheReadingCannotBeRecorded() {
        UUID opened = insertCase("4321.00", 0);

        whileTheAuditLogAcceptsOnly("action <> 'READ_CASE'", () -> {
            HttpResponse<String> response = get("/api/cases/" + opened);
            assertProblem(response, 500);
            assertThat(response.body()).doesNotContain("4321", "reasons", "senderAccountId", "broken");
            assertProblem(get("/api/cases/" + UUID.randomUUID()), 500);
        });

        assertThat(auditedBy(analyst)).isEmpty();
    }

    @Test
    void anAddressThatIsNoCaseIdIsNeitherRepeatedNorRecorded(CapturedOutput output) {
        HttpResponse<String> response = get("/api/cases/1000000001");

        assertProblem(response, 400);
        assertThat(json(response).get("detail").asString()).isEqualTo("The ID in the address must be a UUID");
        assertThat(output.getAll()).doesNotContain("1000000001");
        assertThat(auditedBy(analyst)).isEmpty();
    }

    @Test
    void theHeaderChoosesTheVersion() {
        String path = "/api/cases/" + insertCase("5000.00", 0);

        for (String address : List.of(path, LIST)) {
            assertThat(send(as(analystToken(), uri(address)).header("API-Version", "1").build()).statusCode())
                    .isEqualTo(200);
            assertProblem(send(as(analystToken(), uri(address)).header("API-Version", "2").build()), 400);
        }
    }

    private static void assertProblem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
    }
}
