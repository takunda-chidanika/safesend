package com.safesend.cases.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.CaseTest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class ResolveApiTest extends CaseTest {

    private static final String NOTE = "Called the customer";

    private final UUID colleague = UUID.randomUUID();

    @ParameterizedTest
    @CsvSource({"APPROVE, APPROVED", "REJECT, REJECTED"})
    void savesTheDecisionTheNoteTheEventAndTheAuditEntry(String decision, String status) {
        UUID id = insertCase("5000.00", 1);

        HttpResponse<String> response = resolve(id, decision, "  " + NOTE + "\n");

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode shown = json(response);
        assertThat(shown.get("status").asString()).isEqualTo(status);
        assertThat(shown.get("note").asString()).isEqualTo(NOTE);
        assertThat(shown.get("resolvedBy").asString()).isEqualTo(analyst.toString());
        assertThat(shown.get("resolvedAt").asString()).isNotEmpty();
        assertThat(json(get("/api/cases/" + id))).isEqualTo(shown);

        assertThat(events(id)).hasSize(1);
        JsonNode event = JSON.readTree(events(id).get(0));
        assertThat(event.get("occurredAt")).isEqualTo(shown.get("resolvedAt"));
        assertThat(event.get("correlationId").asString()).isEqualTo(correlationOf(id));
        assertThat(event.at("/data/decision").asString()).isEqualTo(decision);
        assertThat(event.at("/data/resolvedBy").asString()).isEqualTo(analyst.toString());
        assertThat(event.at("/data/amount").asString()).isEqualTo("5000.00");
        for (String same : List.of("transferId", "senderAccountId", "recipientAccountId")) {
            assertThat(event.get("data").get(same)).isEqualTo(shown.get(same));
        }
        assertThat(event.at("/data/caseId").asString()).isEqualTo(id.toString());
        assertThat(auditedBy(analyst)).first().isEqualTo(entry(analyst, id, status, null));
        assertThat(db.sql("SELECT author::text FROM case_notes WHERE case_id = ?").param(id).query(String.class).single())
                .isEqualTo(analyst.toString());
    }

    @Test
    void aDecidedCaseLeavesTheList() {
        UUID id = insertCase("5000.00", 10_000);
        assertThat(get("/api/cases?status=OPEN").body()).contains(id.toString());

        resolve(id, "APPROVE", NOTE);

        assertThat(get("/api/cases?status=OPEN").body()).doesNotContain(id.toString());
    }

    @Test
    void ofTwoAnalystsAtTheSameMomentOnlyOneDecides() throws Exception {
        String mine = analystToken();
        String theirs = KEYCLOAK.token(colleague, "analyst");
        for (int round = 0; round < 20; round++) {
            UUID id = insertCase("5000.00", 1);

            List<HttpResponse<String>> answers = together(List.of(
                    () -> resolve(id, "APPROVE", NOTE, mine), () -> resolve(id, "REJECT", NOTE, theirs)));

            boolean approved = answers.get(0).statusCode() == 200;
            assertProblem(answers.get(approved ? 1 : 0), 409);
            assertThat(answers.get(approved ? 0 : 1).statusCode()).isEqualTo(200);
            assertThat(status(id)).isEqualTo(approved ? "APPROVED" : "REJECTED");
            assertThat(notesOf(id)).isEqualTo(1);
            assertThat(events(id)).singleElement().asString()
                    .contains(approved ? "\"decision\":\"APPROVE\"" : "\"decision\":\"REJECT\"")
                    .contains((approved ? analyst : colleague).toString());
        }
    }

    @Test
    void theSameRequestTenTimesAtOnceIsOneDecision() throws Exception {
        UUID id = insertCase("5000.00", 1);

        List<HttpResponse<String>> answers = together(Collections.nCopies(10, () -> resolve(id, "APPROVE", NOTE)));

        assertThat(answers).extracting(HttpResponse::statusCode).containsOnly(200);
        assertThat(answers).extracting(HttpResponse::body).containsOnly(answers.get(0).body());
        assertThat(events(id)).hasSize(1);
        assertThat(notesOf(id)).isEqualTo(1);
        assertThat(auditedBy(analyst)).extracting(Audit::outcome).hasSize(10).startsWith("APPROVED")
                .containsOnlyOnce("APPROVED").containsOnly("APPROVED", "REPLAYED");
    }

    @Test
    void refusesAnyOtherDecisionOnADecidedCase() {
        UUID id = insertCase("5000.00", 1);
        String first = resolve(id, "APPROVE", NOTE).body();

        assertProblem(resolve(id, "REJECT", NOTE), 409);
        assertProblem(resolve(id, "APPROVE", "Another note"), 409);
        HttpResponse<String> late = resolve(id, "APPROVE", NOTE, KEYCLOAK.token(colleague, "analyst"));

        assertProblem(late, 409);
        assertThat(json(late).get("code").asString()).isEqualTo("ALREADY_RESOLVED");
        assertThat(late.body()).doesNotContain(NOTE, analyst.toString());
        assertThat(get("/api/cases/" + id).body()).isEqualTo(first);
        assertThat(events(id)).hasSize(1);
        assertThat(auditedBy(analyst)).startsWith(entry(analyst, id, "APPROVED", null),
                entry(analyst, id, "REFUSED", "ALREADY_RESOLVED"), entry(analyst, id, "REFUSED", "ALREADY_RESOLVED"));
        assertThat(auditedBy(colleague)).containsExactly(entry(colleague, id, "REFUSED", "ALREADY_RESOLVED"));
    }

    @Test
    void refusesAndRecordsAnUnknownCase() {
        UUID unknown = UUID.randomUUID();

        assertProblem(resolve(unknown, "APPROVE", NOTE), 404);

        assertThat(auditedBy(analyst)).containsExactly(entry(analyst, unknown, "REFUSED", "CASE_NOT_FOUND"));
    }

    @Test
    void aRefusalThatCannotBeRecordedIsAnError() {
        UUID id = insertCase("5000.00", 1);
        resolve(id, "APPROVE", NOTE);

        whileTheAuditLogAcceptsOnly("outcome <> 'REFUSED'", () -> {
            assertProblem(resolve(id, "REJECT", NOTE), 500);
            assertProblem(resolve(UUID.randomUUID(), "REJECT", NOTE), 500);
        });
    }

    @Test
    void decidesNothingThatItCannotRecord() {
        UUID id = insertCase("5000.00", 1);

        whileTheAuditLogAcceptsOnly("outcome <> 'APPROVED'", () -> assertProblem(resolve(id, "APPROVE", NOTE), 500));

        assertStillOpen(id);
        assertThat(resolve(id, "APPROVE", NOTE).statusCode()).isEqualTo(200);
        whileTheAuditLogAcceptsOnly("outcome <> 'REPLAYED'", () -> assertProblem(resolve(id, "APPROVE", NOTE), 500));
        assertThat(events(id)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"outbox", "case_notes"})
    void decidesNothingWhenTheEventOrTheNoteCannotBeSaved(String table, CapturedOutput output) {
        UUID id = insertCase("5000.00", 1);

        db.sql("ALTER TABLE " + table + " ADD CONSTRAINT broken CHECK (false) NOT VALID").update();
        try {
            assertProblem(resolve(id, "APPROVE", NOTE), 500);
        } finally {
            db.sql("ALTER TABLE " + table + " DROP CONSTRAINT broken").update();
        }

        assertThat(output.getAll()).contains("violates check constraint").doesNotContain(NOTE);
        assertStillOpen(id);
        assertThat(resolve(id, "APPROVE", NOTE).statusCode()).isEqualTo(200);
    }

    /** Every statement succeeds. The deferred trigger refuses only when the transaction commits. */
    @Test
    void aCommitThatFailsIsNoDecisionAndLeavesNoLineInTheLog(CapturedOutput output) {
        UUID id = insertCase("5000.00", 1);

        db.sql("""
                CREATE CONSTRAINT TRIGGER broken AFTER INSERT ON audit_log DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION refuse_change()""").update();
        try {
            assertProblem(resolve(id, "APPROVE", NOTE), 500);
        } finally {
            db.sql("DROP TRIGGER broken ON audit_log").update();
        }

        assertThat(output.getAll()).contains("INSERT is refused").doesNotContain("APPROVED");
        assertStillOpen(id);
        assertThat(resolve(id, "APPROVE", NOTE).statusCode()).isEqualTo(200);
        assertThat(output.getAll()).containsOnlyOnce("APPROVED");
    }

    /** Each text is one JSON value for the note. What is an account number is tested in CaseNoteTest. */
    @ParameterizedTest
    @ValueSource(strings = {"null", "7", "7.5", "true", "[\"text\"]", "{}", "\"\"", "\"  \\n \"", "\"a\\u0000b\"",
            "\"a\\ud800b\"", "\"Account 1000000002\"", "\"Account 1000 000 002\""})
    void refusesABadNoteWithoutRepeatingIt(String note, CapturedOutput output) {
        UUID id = insertCase("5000.00", 1);

        HttpResponse<String> response = post(id, "{\"decision\":\"APPROVE\",\"note\":" + note + "}", analystToken());

        assertProblem(response, 400);
        assertThat(response.body() + output.getAll()).doesNotContain("1000000002", "1000 000 002");
        assertStillOpen(id);
        assertThat(auditedBy(analyst)).isEmpty();
    }

    @Test
    void countsTheCharactersOfTheTrimmedNote() {
        UUID id = insertCase("5000.00", 1);
        // Two chars in Java each, but one character for the analyst and for PostgreSQL.
        String longest = "\uD83D\uDE00".repeat(500);

        assertProblem(resolve(id, "APPROVE", longest + "x"), 400);
        assertProblem(resolve(id, "APPROVE", "x".repeat(501)), 400);
        assertThat(json(resolve(id, "APPROVE", " " + longest + " ")).get("note").asString()).isEqualTo(longest);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"note\":\"contentOfTheNote\"}",
            "{\"decision\":null,\"note\":\"contentOfTheNote\"}",
            "{\"decision\":\"approve\",\"note\":\"contentOfTheNote\"}",
            "{\"decision\":\"contentOfTheNote\",\"note\":\"contentOfTheNote\"}",
            "{\"decision\":\"OPEN\",\"note\":\"contentOfTheNote\"}",
            "{\"decision\":\"\",\"note\":\"contentOfTheNote\"}",
            "{\"decision\":0,\"note\":\"contentOfTheNote\"}",
            "{\"decision\":\"APPROVE\"}",
            "{\"decision\":\"APPROVE\",\"note\":\"contentOfTheNote\",\"contentOfTheNote\":1}",
            "{\"decision\":\"APPROVE\",\"note\":\"contentOfTheNote\"",
            "{\"decision\":\"APPROVE\",\"note\":contentOfTheNote}",
            "{\"decision\":\"APPROVE\",\"note\":\"contentOfTheNote\"} contentOfTheNote",
            "[]", "null", ""})
    void refusesAnyOtherBodyWithoutRepeatingIt(String body, CapturedOutput output) {
        UUID id = insertCase("5000.00", 1);

        HttpResponse<String> response = post(id, body, analystToken());

        assertProblem(response, 400);
        assertThat(response.body() + output.getAll()).doesNotContain("contentOfTheNote");
        assertStillOpen(id);
    }

    @Test
    void theNoteIsOnlyInItsOwnTable(CapturedOutput output) {
        UUID id = insertCase("5000.00", 10_000);
        resolve(id, "APPROVE", "contentOfTheNote");
        resolve(id, "APPROVE", "contentOfTheNote");
        resolve(id, "REJECT", "contentOfTheNote");
        resolve(UUID.randomUUID(), "REJECT", "contentOfTheNote");

        assertThat(get("/api/cases/" + id).body()).contains("contentOfTheNote");
        for (String table : List.of("outbox", "audit_log", "cases", "processed_events")) {
            assertThat(db.sql("SELECT count(*) FROM " + table + " AS saved WHERE saved::text LIKE '%contentOfTheNote%'")
                    .query(Integer.class).single()).as(table).isZero();
        }
        assertThat(output.getAll()).contains("APPROVED").doesNotContain("contentOfTheNote");
    }

    @Test
    void refusesAnUnknownVersionAndAnAddressThatIsNoCaseId() {
        UUID id = insertCase("5000.00", 1);
        String body = "{\"decision\":\"APPROVE\",\"note\":\"Checked\"}";

        assertProblem(send(as(analystToken(), uri("/api/cases/" + id + "/resolve")).header("API-Version", "2")
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(body)).build()), 400);
        assertProblem(send(as(analystToken(), uri("/api/cases/1000000002/resolve"))
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(body)).build()), 400);
        assertStillOpen(id);
    }

    private void assertStillOpen(UUID id) {
        assertThat(status(id)).isEqualTo("OPEN");
        assertThat(notesOf(id)).isZero();
        assertThat(events(id)).isEmpty();
    }

    private String correlationOf(UUID id) {
        return db.sql("SELECT correlation_id::text FROM cases WHERE id = ?").param(id).query(String.class).single();
    }

    private static Audit entry(UUID actor, UUID caseId, String outcome, String reason) {
        return new Audit(actor.toString(), "RESOLVE_CASE", "CASE", caseId, outcome, reason);
    }

    private static void assertProblem(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(json(response).get("status").asInt()).isEqualTo(status);
    }
}
