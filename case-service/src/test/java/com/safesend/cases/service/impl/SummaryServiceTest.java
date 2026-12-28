package com.safesend.cases.service.impl;

import static java.util.Collections.nCopies;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import com.safesend.cases.TestFraud;
import com.safesend.cases.client.FraudSummaryClient;
import com.safesend.cases.repository.AuditLogRepository;
import com.safesend.cases.repository.CaseRepository;
import com.safesend.cases.repository.SummaryRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Each test starts without cases, without a token and with its own memory of failures. */
@ExtendWith(OutputCaptureExtension.class)
class SummaryServiceTest extends CaseTest {

    /** Replaced by the payment's own ID. */
    private static final UUID ANY = new UUID(0, 0);

    @Autowired
    private TransactionOperations transaction;
    @Autowired
    private FraudSummaryClient fraud;
    @Autowired
    private CaseRepository cases;
    @Autowired
    private SummaryRepository summaries;
    @Autowired
    private AuditLogRepository auditLog;
    @Autowired
    private OAuth2AuthorizedClientService tokens;
    @Autowired
    private ScheduledTaskHolder schedule;

    private final MovingClock clock = new MovingClock();
    private SummaryServiceImpl service;

    @BeforeEach
    void startAgain() {
        db.sql("WITH notes AS (DELETE FROM case_notes) DELETE FROM cases").update();
        tokens.removeAuthorizedClient("fraud", "anonymousUser");
        service = anotherCopy();
    }

    @AfterEach
    void repairKeycloak() {
        FRAUD.giveTokens(200, 300);
    }

    @Test
    void savesTheSummaryWithOneAuditEntryAndShowsItInTheCase(CapturedOutput output) {
        UUID id = insertCase("5000.00", 0);
        JsonNode before = json(get("/api/cases/" + id));
        assertThat(before.get("summary").isNull()).isTrue();

        service.addMissing();
        service.addMissing();

        JsonNode after = json(get("/api/cases/" + id));
        var expected = (ObjectNode) JSON.readTree(TestFraud.good(transferOf(id)));
        expected.remove("transferId");
        assertThat(after.get("summary")).isEqualTo(expected);
        ((ObjectNode) after).set("summary", before.get("summary"));
        assertThat(after).as("everything else stays the same").isEqualTo(before);
        assertThat(FRAUD.asked(transferOf(id))).isEqualTo(1);
        assertThat(entries(id)).containsExactly(new Audit("case-service", "ADD_SUMMARY", "CASE", id, "ADDED", null));
        assertThat(db.sql("""
                SELECT a.correlation_id = c.correlation_id FROM audit_log a JOIN cases c ON c.id = a.entity_id
                WHERE a.action = 'ADD_SUMMARY' AND c.id = ?""").param(id).query(Boolean.class).single()).isTrue();
        assertThat(db.sql("SELECT count(*) FROM audit_log saved WHERE saved::text LIKE ?")
                .param("%" + TestFraud.TEXT + "%").query(Integer.class).single()).isZero();
        assertThat(auditedBy(analyst)).as("each reading is recorded once").extracting(Audit::action)
                .containsExactly("READ_CASE", "READ_CASE");
        assertNothingLeaked(output);
    }

    /** The case page replaces the case that it shows with this answer. */
    @Test
    void theAnswerToADecisionHasTheSummary() {
        UUID id = insertCase("5000.00", 0);
        service.addMissing();
        JsonNode summary = json(get("/api/cases/" + id)).get("summary");

        JsonNode decided = json(resolve(id, "APPROVE", "Checked"));

        assertThat(decided.at("/summary/whatHappened").asString()).isEqualTo(TestFraud.TEXT);
        assertThat(decided.get("summary")).isEqualTo(summary);
        assertThat(json(get("/api/cases/" + id))).isEqualTo(decided);
    }

    @Test
    void theAnswerToARepeatedDecisionHasTheSummaryToo() {
        UUID id = insertCase("5000.00", 0);
        service.addMissing();
        String decided = resolve(id, "REJECT", "Checked").body();

        String repeated = resolve(id, "REJECT", "Checked").body();

        assertThat(repeated).isEqualTo(decided).contains(TestFraud.TEXT);
        assertThat(auditedBy(analyst)).extracting(Audit::outcome).containsExactly("REJECTED", "REPLAYED");
    }

    @Test
    void aDecisionWithoutASummarySaysNull() {
        UUID id = insertCase("5000.00", 0);

        assertThat(json(resolve(id, "APPROVE", "Checked")).get("summary").isNull()).isTrue();
        assertThat(json(resolve(id, "APPROVE", "Checked")).get("summary").isNull()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 400, 401, 403, 404, 500, 503})
    void aCaseThatFailsWaitsAndHoldsUpNoOther(int status, CapturedOutput output) {
        UUID failing = insertCase("5000.00", 9);
        UUID other = insertCase("5000.00", 0);
        FRAUD.answer(transferOf(failing), TestFraud.status(status));

        service.addMissing();
        service.addMissing();

        assertThat(summariesOf(other)).isEqualTo(1);
        assertThat(FRAUD.asked(transferOf(failing))).as("not asked again at once").isEqualTo(1);
        assertThat(summariesOf(failing)).isZero();
        assertThat(entries(failing)).isEmpty();
        assertThat(json(get("/api/cases/" + failing)).get("summary").isNull()).isTrue();
        assertThat(output.getAll()).contains("No summary for case " + failing + " yet, fraud answered " + status
                + ". Next try in 5 seconds");
        assertNothingLeaked(output);
    }

    @Test
    void asksAgainAfterTheWaitButNewCasesComeFirst() {
        UUID failing = insertCase("5000.00", 9);
        FRAUD.answer(transferOf(failing), TestFraud.status(503));
        service.addMissing();
        FRAUD.answer(transferOf(failing), TestFraud.body(TestFraud.good(transferOf(failing))));
        UUID fresh = insertCase("5000.00", 0);

        clock.pass(5);
        service.addMissing();

        assertThat(summariesOf(failing)).isEqualTo(1);
        assertThat(FRAUD.asked()).endsWith(transferOf(failing), transferOf(fresh), transferOf(failing));
    }

    static Stream<String> brokenAnswers() {
        String good = TestFraud.good(ANY);
        return Stream.concat(
                Stream.of("", "null", "[]", "{}", TestFraud.TEXT, good.substring(0, good.length() - 1), good + "x",
                        good + " ".repeat(100_001)),
                Stream.<Map<String, ?>>of(
                        Map.of("transferId", UUID.randomUUID()), Map.of("transferId", 1),
                        Map.of("writtenBy", "HUMAN"), Map.of("writtenBy", "rules"), Map.of("writtenBy", 1),
                        Map.of("whatHappened", ""), Map.of("whatHappened", "x".repeat(601)), Map.of("whatHappened", 5),
                        Map.of("whatHappened", "a" + (char) 0), Map.of("whatHappened", "a" + (char) 27),
                        Map.of("reasons", List.of()), Map.of("reasons", "x"), Map.of("reasons", List.of("x")),
                        Map.of("reasons", nCopies(11, reason("CODE", "Why"))),
                        Map.of("reasons", List.of(reason("", "Why"))),
                        Map.of("reasons", List.of(reason("C".repeat(51), "Why"))),
                        Map.of("reasons", List.of(reason("CODE", ""))),
                        Map.of("reasons", List.of(reason("CODE", "x".repeat(301)))),
                        Map.of("reasons", List.of(Map.of("code", "CODE"))),
                        Map.of("whatToCheck", List.of()), Map.of("whatToCheck", List.of("a", "b", "c", "d")),
                        Map.of("whatToCheck", List.of("x".repeat(201))), Map.of("whatToCheck", List.of("")),
                        Map.of("whatToCheck", List.of(1)),
                        Map.of("createdAt", "yesterday"), Map.of("createdAt", "2026-13-28T10:15:30Z"),
                        Map.of("createdAt", "2026-12-28T10:15:30+02:00"), Map.of("createdAt", 5))
                        .map(change -> with(good, change)));
    }

    /** A text that is too long, or about another payment, must never reach the analyst. */
    @ParameterizedTest
    @MethodSource("brokenAnswers")
    void refusesAnAnswerThatBreaksTheContract(String answer, CapturedOutput output) {
        UUID id = insertCase("5000.00", 9);
        UUID other = insertCase("5000.00", 0);
        FRAUD.answer(transferOf(id), TestFraud.body(answer.replace(ANY.toString(), transferOf(id).toString())));

        service.addMissing();

        assertThat(summariesOf(id)).isZero();
        assertThat(entries(id)).isEmpty();
        assertThat(summariesOf(other)).isEqualTo(1);
        assertThat(output.getAll()).contains("No summary for case " + id + " yet, the answer ");
        assertNothingLeaked(output);
    }

    @Test
    void acceptsTheLongestAllowedAnswerAndUnknownFields() {
        UUID id = insertCase("5000.00", 0);
        // Two chars in Java, but one character for fraud and for PostgreSQL.
        String character = Character.toString(0x1F600);
        FRAUD.answer(transferOf(id), TestFraud.body(with(TestFraud.good(transferOf(id)), Map.of(
                "writtenBy", "AI", "addedLater", true, "whatHappened", character.repeat(600),
                "reasons", nCopies(10, reason("C".repeat(50), character.repeat(300))),
                "whatToCheck", nCopies(3, character.repeat(200))))));

        service.addMissing();

        JsonNode shown = json(get("/api/cases/" + id)).get("summary");
        assertThat(shown.propertyNames()).containsExactlyInAnyOrder("writtenBy", "whatHappened", "reasons",
                "whatToCheck", "createdAt");
        assertThat(shown.get("writtenBy").asString()).isEqualTo("AI");
        assertThat(shown.get("whatHappened").asString()).isEqualTo(character.repeat(600));
        assertThat(shown.get("reasons").size()).isEqualTo(10);
    }

    @Test
    void anAnswerThatNeverEndsIsGivenUpAfterTheTimeLimit(CapturedOutput output) {
        UUID id = insertCase("5000.00", 9);
        UUID other = insertCase("5000.00", 0);
        FRAUD.answer(transferOf(id), TestFraud.trickling());
        long start = System.nanoTime();

        service.addMissing();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
        assertThat(summariesOf(id)).isZero();
        assertThat(summariesOf(other)).isEqualTo(1);
        assertThat(output.getAll()).contains("fraud did not answer");
    }

    /** Spring replaces a token in its last minute, so one that lasts 30 seconds is always old. */
    @ParameterizedTest
    @CsvSource({"300, 1", "30, 3"})
    void usesOneTokenUntilItIsAboutToExpire(int seconds, int expected) {
        FRAUD.giveTokens(200, seconds);
        int before = FRAUD.tokens();
        List<UUID> all = Stream.generate(() -> insertCase("5000.00", 0)).limit(3).toList();

        service.addMissing();

        assertThat(all).allSatisfy(id -> assertThat(summariesOf(id)).isEqualTo(1));
        assertThat(FRAUD.tokens() - before).isEqualTo(expected);
    }

    @Test
    void aRefusedTokenIsReplacedAtTheNextTry(CapturedOutput output) {
        insertCase("5000.00", 0);
        service.addMissing();
        FRAUD.refuseTheCurrentToken();
        int before = FRAUD.tokens();
        UUID id = insertCase("5000.00", 0);

        service.addMissing();
        assertThat(summariesOf(id)).isZero();
        assertThat(output.getAll()).contains("fraud answered 401");
        clock.pass(5);
        service.addMissing();

        assertThat(summariesOf(id)).isEqualTo(1);
        assertThat(FRAUD.tokens() - before).isEqualTo(1);
        assertNothingLeaked(output);
    }

    @ParameterizedTest
    @CsvSource({"400, unauthorized_client", "401, Unauthorized", "500, InternalServerError"})
    void withoutATokenFraudIsNotAskedAndLaterItWorksAgain(int status, String reason, CapturedOutput output) {
        FRAUD.giveTokens(status, 300);
        UUID id = insertCase("5000.00", 0);
        UUID decided = insertCase("5000.00", 0);

        service.addMissing();

        assertThat(FRAUD.asked(transferOf(id))).isZero();
        assertThat(output.getAll()).containsPattern("yet, Keycloak gave no token, .*" + reason);
        assertThat(resolve(decided, "APPROVE", "Checked").statusCode()).isEqualTo(200);
        FRAUD.giveTokens(200, 300);
        clock.pass(5);
        service.addMissing();
        assertThat(summariesOf(id)).isEqualTo(1);
        assertThat(summariesOf(decided)).isZero();
        assertNothingLeaked(output);
    }

    /** It accepts the connection but never answers. The limit for a token is 5 seconds. */
    @Test
    void aHangingKeycloakEndsTheTryAndLaterItWorksAgain(CapturedOutput output) {
        FRAUD.hangOnTokens();
        UUID id = insertCase("5000.00", 0);
        long start = System.nanoTime();

        service.addMissing();

        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(Duration.ofSeconds(4), Duration.ofSeconds(8));
        assertThat(FRAUD.asked(transferOf(id))).isZero();
        assertThat(output.getAll()).contains("No summary for case " + id + " yet, Keycloak gave no token");
        FRAUD.giveTokens(200, 300);
        clock.pass(5);
        service.addMissing();
        assertThat(summariesOf(id)).isEqualTo(1);
        assertNothingLeaked(output);
    }

    /** Fraud answers only when both copies have asked, so each of them has a summary to save. */
    @Test
    void twoCopiesOfTheServiceSaveOneSummary(CapturedOutput output) throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID id = insertCase("5000.00", 0);
            var bothAsked = new CountDownLatch(2);
            FRAUD.answer(transferOf(id), (exchange, asked) -> {
                bothAsked.countDown();
                bothAsked.await();
                TestFraud.body(TestFraud.good(asked)).send(exchange, asked);
            });

            together(nCopies(2, () -> {
                anotherCopy().addMissing();
                return true;
            }));

            assertThat(summariesOf(id)).isEqualTo(1);
            assertThat(entries(id)).hasSize(1);
        }
        assertThat(output.getAll()).contains("no longer needed").doesNotContain(" ERROR ", "SqlExceptionHelper", "No summary for case");
    }

    @Test
    void aSummaryThatArrivesAfterTheDecisionIsDropped(CapturedOutput output) {
        UUID id = insertCase("5000.00", 0);
        UUID transfer = transferOf(id);
        FRAUD.answer(transfer, (exchange, asked) -> {
            resolve(id, "APPROVE", "Checked");
            TestFraud.body(TestFraud.good(asked)).send(exchange, asked);
        });

        service.addMissing();
        service.addMissing();

        assertThat(status(id)).isEqualTo("APPROVED");
        assertThat(events(id)).hasSize(1);
        assertThat(summariesOf(id)).isZero();
        assertThat(entries(id)).isEmpty();
        assertThat(FRAUD.asked(transfer)).isEqualTo(1);
        assertThat(output.getAll()).contains("no longer needed").doesNotContain(" ERROR ", "SqlExceptionHelper", "No summary for case");
    }

    @Test
    void savesNoSummaryThatItCannotRecord(CapturedOutput output) {
        UUID id = insertCase("5000.00", 0);

        whileTheAuditLogAcceptsOnly("action <> 'ADD_SUMMARY'", service::addMissing);

        assertThat(summariesOf(id)).isZero();
        assertThat(entries(id)).isEmpty();
        assertNothingLeaked(output);
        clock.pass(5);
        service.addMissing();
        assertThat(summariesOf(id)).isEqualTo(1);
        assertThat(entries(id)).hasSize(1);
    }

    /** 29 and not 30 days, because the job runs once a day and the privacy notice promises up to 30. */
    @Test
    void after29DaysTheSummaryIsGoneAndIsNeverAskedForAgain() {
        UUID old = insertCase("5000.00", 40);
        UUID younger = insertCase("5000.00", 40);
        service.addMissing();
        clock.pass(60);
        openedDaysAgo(old, 29);
        openedDaysAgo(younger, 28);

        service.deleteExpired();
        service.addMissing();

        assertThat(summariesOf(old)).isZero();
        assertThat(summariesOf(younger)).isEqualTo(1);
        assertThat(FRAUD.asked(transferOf(old))).isEqualTo(1);
        assertThat(status(old)).isEqualTo("OPEN");
        assertThat(entries(old)).hasSize(1);
        assertThat(json(get("/api/cases/" + old)).get("summary").isNull()).isTrue();
    }

    @Test
    void aDeletionThatFailsIsTriedAgainWithinAnHour(CapturedOutput output) {
        UUID old = insertCase("5000.00", 40);
        service.addMissing();
        openedDaysAgo(old, 30);

        db.sql("""
                CREATE TRIGGER broken BEFORE DELETE ON case_summaries
                FOR EACH ROW EXECUTE FUNCTION refuse_change()""").update();
        try {
            service.deleteExpired();
        } finally {
            db.sql("DROP TRIGGER broken ON case_summaries").update();
        }
        assertThat(summariesOf(old)).isEqualTo(1);
        assertThat(output.getAll()).contains("Old summaries could not be deleted").doesNotContain("\tat ");

        service.deleteExpired();
        service.deleteExpired();

        assertThat(summariesOf(old)).isZero();
        assertThat(output.getAll()).containsOnlyOnce("Deleted 1 summaries").doesNotContain("Deleted 0");
        assertThat(schedule.getScheduledTasks()).map(ScheduledTask::getTask)
                .filteredOn(task -> task.toString().contains("SummaryServiceImpl.deleteExpired")).singleElement()
                .isInstanceOfSatisfying(FixedDelayTask.class,
                        task -> assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofHours(1)));
    }

    @Test
    void aStoredCaseThatCannotBeReadHoldsUpNoOther() {
        UUID damaged = insertCase("5000.00", 9);
        UUID other = insertCase("5000.00", 0);
        db.sql("UPDATE cases SET reasons = '{damaged}' WHERE id = ?").param(damaged).update();

        service.addMissing();

        assertThat(summariesOf(damaged)).isZero();
        assertThat(summariesOf(other)).isEqualTo(1);
    }

    @Test
    void aSavedSummaryCannotBeChanged() {
        UUID id = insertCase("5000.00", 0);
        service.addMissing();

        assertThatThrownBy(() -> db.sql("UPDATE case_summaries SET written_by = 'AI' WHERE case_id = ?").param(id)
                .update()).hasMessageContaining("UPDATE is refused");
    }

    private static class MovingClock extends Clock {

        private Instant now = Instant.now();

        void pass(int seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private SummaryServiceImpl anotherCopy() {
        return new SummaryServiceImpl(transaction, fraud, cases, summaries, auditLog, clock);
    }

    private static Map<String, String> reason(String code, String explanation) {
        return Map.of("code", code, "explanation", explanation);
    }

    private static String with(String answer, Map<String, ?> change) {
        var changed = (ObjectNode) JSON.readTree(answer);
        change.forEach((field, value) -> changed.set(field, JSON.<JsonNode>valueToTree(value)));
        return JSON.writeValueAsString(changed);
    }

    private void openedDaysAgo(UUID id, int days) {
        db.sql("UPDATE cases SET opened_at = now() - ? * interval '1 day' WHERE id = ?").params(days, id).update();
    }

    private UUID transferOf(UUID id) {
        return db.sql("SELECT transfer_id FROM cases WHERE id = ?").param(id).query(UUID.class).single();
    }

    private int summariesOf(UUID id) {
        return db.sql("SELECT count(*) FROM case_summaries WHERE case_id = ?").param(id).query(Integer.class).single();
    }

    private List<Audit> entries(UUID id) {
        return db.sql("""
                SELECT actor, action, entity_type, entity_id, outcome, reason_code FROM audit_log
                WHERE entity_id = ? AND action = 'ADD_SUMMARY'""").param(id).query(Audit.class).list();
    }

    private static void assertNothingLeaked(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(TestFraud.TEXT, "Why ", "contentOfTheToken", TestFraud.SECRET,
                "client_secret");
    }
}
