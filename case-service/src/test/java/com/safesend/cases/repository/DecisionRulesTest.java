package com.safesend.cases.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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
    void casesThatWereOpenBeforeTheUpgradeStayValid() {
        var flyway = Flyway.configure().locations("classpath:db/migration").schemas("before_upgrade")
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        flyway.target("1").load().migrate();
        db.sql("""
                INSERT INTO before_upgrade.cases (id, transfer_id, sender_account_id, recipient_account_id, amount,
                    currency, reasons, decided_by, correlation_id, status, held_since, opened_at)
                SELECT id, transfer_id, sender_account_id, recipient_account_id, amount, currency, reasons, decided_by,
                    correlation_id, status, held_since, opened_at FROM public.cases WHERE id = ?""")
                .param(insertCase("5000.00", 1)).update();

        flyway.target("latest").load().migrate();

        assertThat(db.sql("SELECT status FROM before_upgrade.cases").query(String.class).list()).containsExactly("OPEN");
    }
}
