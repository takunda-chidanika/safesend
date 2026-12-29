package com.safesend.cases.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.SetAsideTest;
import com.safesend.cases.service.SetAsideEventService;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class SetAsideApiTest extends SetAsideTest {

    private static final byte[] CONTENT = "contentOfTheEvent".getBytes(StandardCharsets.UTF_8);
    private static final String ACTION = "REPLAY_EVENT";
    private static final String ENTITY = "SET_ASIDE_EVENT";

    @Autowired
    private SetAsideEventService events;

    @Autowired
    private ScheduledTaskHolder schedule;

    @Test
    void anEmptyListIsNoError() {
        assertThat(get(LIST).body()).isEqualTo("{\"events\":[],\"openCount\":0,\"hasMore\":false}");
    }

    @Test
    void saysWhereWhyAndWhenButNeverTheContentOrThePayment() {
        UUID id = event("1 hour");

        HttpResponse<String> response = get(LIST);

        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode event = json(response).get("events").get(0);
        assertThat(event.propertyNames())
                .containsExactly("id", "service", "position", "reason", "setAsideAt", "status");
        assertThat(event.get("id").asString()).isEqualTo(id.toString());
        assertThat(event.get("service").asString()).isEqualTo("WALLET");
        assertThat(event.get("position").asString()).matches("transfer[.]scored/3/[0-9]+");
        assertThat(event.get("reason").asString()).isEqualTo("UNKNOWN_TRANSFER");
        assertThat(Instant.parse(event.get("setAsideAt").asString())).isBefore(Instant.now().minusSeconds(3500));
        assertThat(event.get("status").asString()).isEqualTo("OPEN");
        assertThat(response.body()).doesNotContain("contentOfTheEvent", correlationOf(id).toString());
        assertThat(auditedBy(analyst)).as("not recorded, like the list of cases").isEmpty();
    }

    @Test
    void openOnesComeFirstAndThenTheNewest() {
        UUID oldOpen = event("3 days");
        UUID newOpen = event("2 days");
        UUID sent = event("1 hour");
        UUID sending = event("2 hours");
        replay(sending);
        replay(sent);
        events.markSent(sent);

        JsonNode list = json(get(LIST));

        assertThat(list.get("events").findValuesAsString("id"))
                .containsExactly(newOpen.toString(), oldOpen.toString(), sent.toString(), sending.toString());
        assertThat(list.get("events").findValuesAsString("status")).containsExactly("OPEN", "OPEN", "SENT", "SENDING");
        assertThat(list.get("openCount").asInt()).isEqualTo(2);
    }

    @Test
    void showsAtMostFiftyAndCountsAllOpenOnes() {
        for (int i = 0; i < 50; i++) {
            event("1 day");
        }
        assertThat(json(get(LIST)).get("hasMore").asBoolean()).isFalse();
        event("1 day");

        JsonNode list = json(get(LIST));

        assertThat(list.get("events").size()).isEqualTo(50);
        assertThat(list.get("openCount").asInt()).isEqualTo(51);
        assertThat(list.get("hasMore").asBoolean()).isTrue();
    }

    @Test
    void onlyTheFirstClickCounts(CapturedOutput output) {
        UUID id = event("1 hour");

        HttpResponse<String> first = replay(id);
        Instant requested = requestedAt(id);
        HttpResponse<String> second = replay(id);
        events.markSent(id);
        HttpResponse<String> third = replay(id);

        assertThat(List.of(first, second, third)).extracting(HttpResponse::statusCode).containsOnly(202);
        assertThat(List.of(first, second, third)).extracting(answer -> json(answer).get("status").asString())
                .containsExactly("SENDING", "SENDING", "SENT");
        assertThat(json(first)).isEqualTo(json(second));
        assertThat(requestedAt(id)).isEqualTo(requested);
        assertThat(auditedBy(analyst)).containsExactly(entry(id, "REQUESTED"), entry(id, "REPLAYED"),
                entry(id, "REPLAYED"));
        assertThat(db.sql("SELECT correlation_id FROM audit_log WHERE entity_id = ?").param(id).query(UUID.class).list())
                .containsOnly(correlationOf(id));
        assertThat(output.getAll()).doesNotContain("contentOfTheEvent");
    }

    @Test
    void tenClicksAtOnceAreOneRequest() throws Exception {
        UUID id = event("1 hour");
        Callable<Integer> click = () -> replay(id).statusCode();

        assertThat(together(Collections.nCopies(10, click))).containsOnly(202);

        assertThat(auditedBy(analyst)).hasSize(10).containsOnlyOnce(entry(id, "REQUESTED"))
                .containsOnly(entry(id, "REQUESTED"), entry(id, "REPLAYED"));
    }

    @Test
    void refusesAndRecordsAnUnknownEvent() {
        UUID unknown = UUID.randomUUID();

        HttpResponse<String> response = replay(unknown);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(auditedBy(analyst)).containsExactly(
                new Audit(analyst.toString(), ACTION, ENTITY, unknown, "REFUSED", "EVENT_NOT_FOUND"));
        assertThat(replay("1", analystToken()).statusCode()).isEqualTo(400);
    }

    @Test
    void aClickThatCannotBeRecordedSendsNothing() {
        UUID id = event("1 hour");

        whileTheAuditLogAcceptsOnly("action <> 'REPLAY_EVENT'", () -> {
            assertThat(replay(id).statusCode()).isEqualTo(500);
            assertThat(replay(UUID.randomUUID()).statusCode()).isEqualTo(500);
        });

        assertThat(statusOf(id)).isEqualTo("OPEN");
        assertThat(events.requestedReplays()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"customer, WRONG_ROLE", "internal, WRONG_ROLE", "'customer,analyst', CONFLICTING_ROLES"})
    void onlyAnAnalystWhoIsNoCustomerMaySeeOrReplay(String roles, String reason) {
        UUID id = event("1 hour");
        String token = KEYCLOAK.token(analyst, roles.split(","));

        assertThat(get(LIST, token).statusCode()).isEqualTo(403);
        assertThat(send(as(token, uri(LIST)).method("HEAD", BodyPublishers.noBody()).build()).statusCode()).isEqualTo(403);
        assertThat(replay(id.toString(), token).statusCode()).isEqualTo(403);

        assertThat(statusOf(id)).isEqualTo("OPEN");
        assertThat(auditedBy(analyst)).containsExactly(refusal("LIST_SET_ASIDE_EVENTS", reason),
                refusal("LIST_SET_ASIDE_EVENTS", reason), refusal(ACTION, reason));
    }

    @Test
    void withoutATokenThereIsNothing() {
        UUID id = event("1 hour");

        assertThat(getWithoutToken(LIST).statusCode()).isEqualTo(401);
        assertThat(send(HttpRequest.newBuilder(uri(LIST + "/" + id + "/replay")).POST(BodyPublishers.noBody()).build())
                .statusCode()).isEqualTo(401);
        assertThat(statusOf(id)).isEqualTo("OPEN");
    }

    @Test
    void after29DaysAnEventIsGoneWhateverItsState(CapturedOutput output) {
        UUID old = event("29 days");
        UUID oldAndRequested = event("30 days");
        UUID younger = event("28 days");
        replay(oldAndRequested);

        events.deleteExpired();
        events.deleteExpired();

        assertThat(List.of(old, oldAndRequested, younger)).extracting(this::statusOf)
                .containsExactly("GONE", "GONE", "OPEN");
        assertThat(auditedBy(analyst)).as("the audit log stays").containsExactly(entry(oldAndRequested, "REQUESTED"));
        assertThat(output.getAll()).containsOnlyOnce("Deleted 2 set-aside events").doesNotContain("Deleted 0");
    }

    @Test
    void aDeletionThatFailsIsTriedAgainWithinAnHour(CapturedOutput output) {
        UUID old = event("30 days");
        db.sql("""
                CREATE TRIGGER broken BEFORE DELETE ON set_aside_events
                FOR EACH ROW EXECUTE FUNCTION refuse_change()""").update();
        try {
            events.deleteExpired();
        } finally {
            db.sql("DROP TRIGGER broken ON set_aside_events").update();
        }

        assertThat(statusOf(old)).isEqualTo("OPEN");
        assertThat(output.getAll()).contains("Old set-aside events could not be deleted").doesNotContain("\tat ");
        assertThat(schedule.getScheduledTasks()).map(ScheduledTask::getTask)
                .filteredOn(task -> task.toString().contains("SetAsideEventServiceImpl.deleteExpired")).singleElement()
                .isInstanceOfSatisfying(FixedDelayTask.class,
                        task -> assertThat(task.getIntervalDuration()).hasHours(1));
    }

    private UUID event(String ago) {
        return insertEvent("transfer.scored", CONTENT, CONTENT, ago);
    }

    private UUID correlationOf(UUID id) {
        return db.sql("SELECT correlation_id FROM set_aside_events WHERE id = ?").param(id).query(UUID.class).single();
    }

    private Instant requestedAt(UUID id) {
        return db.sql("SELECT requested_at FROM set_aside_events WHERE id = ?").param(id).query(Instant.class).single();
    }

    private Audit entry(UUID id, String outcome) {
        return new Audit(analyst.toString(), ACTION, ENTITY, id, outcome, null);
    }

    private Audit refusal(String action, String reason) {
        return new Audit(analyst.toString(), action, "USER", analyst, "REFUSED", reason);
    }
}
