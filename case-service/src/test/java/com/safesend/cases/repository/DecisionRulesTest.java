package com.safesend.cases.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the database refuses, even if the code were wrong. */
class DecisionRulesTest extends CaseTest {

    private static final String SOMEONE = "'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'";

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "status = 'APPROVED'                                       | decided_or_open",
            "status = 'APPROVED', resolved_at = now()                  | decided_or_open",
            "resolved_by = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'       | decided_or_open",
            "status = 'CLOSED', resolved_at = now(), resolved_by = id  | known_status"})
    void aCaseIsOpenOrFullyDecided(String change, String rule) {
        UUID id = insertCase("5000.00", 0);

        assertThatThrownBy(() -> db.sql("UPDATE cases SET " + change + " WHERE id = ?").param(id).update())
                .hasMessageContaining(rule);
    }

    @Test
    void aDecisionNeedsItsNoteAndANoteItsDecision() {
        UUID id = insertCase("5000.00", 0);

        assertThatThrownBy(() -> db.sql("UPDATE cases SET status = 'APPROVED', resolved_at = now(), resolved_by = "
                + SOMEONE + " WHERE id = ?").param(id).update()).hasMessageContaining("decision_has_a_note");
        assertThatThrownBy(() -> db.sql("INSERT INTO case_notes (case_id, author, created_at, text) VALUES (?, "
                + SOMEONE + ", now(), 'x')").param(id).update()).hasMessageContaining("note_belongs_to_a_decision");
        assertThat(status(id)).isEqualTo("OPEN");
    }

    @Test
    void aDecisionAndItsNoteAreFinal() {
        UUID id = insertCase("5000.00", 0);
        resolve(id, "APPROVE", "Checked");

        assertThatThrownBy(() -> db.sql("UPDATE cases SET status = 'REJECTED' WHERE id = ?").param(id).update())
                .hasMessageContaining("final");
        assertThatThrownBy(() -> db.sql("UPDATE case_notes SET text = 'x' WHERE case_id = ?").param(id).update())
                .hasMessageContaining("final");
    }

    @Test
    void aNoteGoesOnlyTogetherWithItsCase() {
        UUID id = insertCase("5000.00", 0);
        resolve(id, "APPROVE", "Checked");

        assertThatThrownBy(() -> db.sql("DELETE FROM case_notes WHERE case_id = ?").param(id).update())
                .hasMessageContaining("decision_has_a_note");
        assertThatThrownBy(() -> db.sql("DELETE FROM cases WHERE id = ?").param(id).update())
                .hasMessageContaining("note_belongs_to_a_decision");
        assertThat(notesOf(id)).isEqualTo(1);

        db.sql("WITH note AS (DELETE FROM case_notes WHERE case_id = ?) DELETE FROM cases WHERE id = ?").params(id, id)
                .update();
        assertThat(notesOf(id)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\n\t", "\u00A0", "\u200B", "\u00AD \uFEFF", "\uFE0F", "\u3164", "\u2800"})
    void aNoteShowsSomething(String text) {
        assertThatThrownBy(() -> insertDecided(text)).hasMessageContaining("note_shows_something");
    }

    @ParameterizedTest
    @ValueSource(strings = {"?", "7", "\u00E9", "\u4F60", "\uD83D\uDE00", "\u200Bok"})
    void anyVisibleCharacterIsEnough(String text) {
        assertThat(notesOf(insertDecided(text))).isEqualTo(1);
    }

    /** A stricter rule for new notes must not hide the cases that were decided before it. */
    @Test
    void aStoredNoteIsShownAsItIsEvenIfItWouldBeRefusedToday() {
        String old = " Account 1000000002 ";
        UUID id = insertDecided(old);

        var response = get("/api/cases/" + id);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).get("note").asString()).isEqualTo(old);
        assertThat(auditedBy(analyst)).extracting(Audit::outcome).containsExactly("ALLOWED");
    }

    /** Puts a decided case with this note straight into the database. */
    private UUID insertDecided(String note) {
        UUID id = insertCase("5000.00", 0);
        db.sql("""
                WITH decided AS (UPDATE cases SET status = 'APPROVED', resolved_at = now(), resolved_by = ? WHERE id = ?)
                INSERT INTO case_notes (case_id, author, created_at, text) VALUES (?, ?, now(), ?)""")
                .params(analyst, id, id, analyst, note).update();
        return id;
    }

    @Test
    void casesThatWereOpenBeforeTheUpgradeStayValid() {
        var flyway = Flyway.configure().locations("classpath:db/migration").schemas("before_upgrade")
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        flyway.target("1").load().migrate();
        db.sql("""
                INSERT INTO before_upgrade.cases (id, transfer_id, sender_account_id, recipient_account_id, amount,
                    currency, reasons, decided_by, correlation_id, status, held_since, opened_at)
                SELECT id, transfer_id, sender_account_id, recipient_account_id, amount, 'ZAR', reasons, decided_by,
                    correlation_id, status, held_since, opened_at FROM public.cases WHERE id = ?""")
                .param(insertCase("5000.00", 1)).update();

        // Not the latest, because V4 refuses every case from before US dollars. See UsDollarsMigrationTest.
        flyway.target("3").load().migrate();

        assertThat(db.sql("SELECT status FROM before_upgrade.cases").query(String.class).list()).containsExactly("OPEN");
    }
}
