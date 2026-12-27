package com.safesend.cases.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuditLogTest extends CaseTest {

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log", "TRUNCATE audit_log"})
    void historyCannotBeChanged(String change) {
        get("/api/cases/" + insertCase("5000.00", 0));

        assertThatThrownBy(() -> db.sql(change).update()).hasMessageContaining("insert-only");
        assertThat(auditedBy(analyst)).hasSize(1);
    }

    @Test
    void aFailedInsertDoesNotPutTheRowInTheError() {
        assertThatThrownBy(() -> insertCase("0.00", 0)).hasStackTraceContaining("cases_amount_check")
                .satisfies(error -> assertThat(error).hasMessageNotContaining("Failing row"));
    }
}
