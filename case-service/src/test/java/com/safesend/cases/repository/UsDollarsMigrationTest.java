package com.safesend.cases.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** An amount in rand must never silently become the same number of dollars. */
class UsDollarsMigrationTest extends CaseTest {

    @Test
    void stopsWithAClearMessageAndChangesNothingIfACaseIsInRand() {
        migrate("with_rand", "3");
        insert("with_rand", "ZAR");
        List<String> before = currencyRules("with_rand");

        assertThatThrownBy(() -> migrate("with_rand", "latest"))
                .hasMessageContaining("cases in ZAR").hasMessageContaining("docker compose down -v")
                .hasMessageContaining("deletes all");

        assertThat(currencyRules("with_rand")).isEqualTo(before).singleElement().asString().contains("ZAR");
        assertThat(db.sql("SELECT currency FROM with_rand.cases").query(String.class).list()).containsExactly("ZAR");
        assertThat(db.sql("SELECT max(version::int) FROM with_rand.flyway_schema_history").query(Integer.class).single())
                .isEqualTo(3);
    }

    @Test
    void allowsOnlyDollarsAfterRunningOnAnEmptyDatabase() {
        migrate("without_cases", "3");

        migrate("without_cases", "latest");

        assertThatCode(() -> insert("without_cases", "USD")).doesNotThrowAnyException();
        assertThatThrownBy(() -> insert("without_cases", "ZAR")).hasMessageContaining("cases_currency_check");
        assertThat(currencyRules("without_cases")).hasSize(1);
    }

    /** With the setting from application.yml that hides the details of database errors, as in the running service. */
    private static void migrate(String schema, String version) {
        Flyway.configure().locations("classpath:db/migration").schemas(schema).target(version)
                .dataSource(POSTGRES.getJdbcUrl() + "&logServerErrorDetail=false", POSTGRES.getUsername(),
                        POSTGRES.getPassword())
                .load().migrate();
    }

    private void insert(String schema, String currency) {
        db.sql("INSERT INTO " + schema + """
                .cases (id, transfer_id, sender_account_id, recipient_account_id, amount, currency, reasons, decided_by,
                    correlation_id, status, held_since, opened_at)
                VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 5000.00, ?,
                    '{A_RULE}', 'OLD', gen_random_uuid(), 'OPEN', now(), now())""").param(currency).update();
    }

    private List<String> currencyRules(String schema) {
        return db.sql("""
                SELECT conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint
                WHERE conrelid = (? || '.cases')::regclass AND contype = 'c'
                    AND pg_get_constraintdef(oid) LIKE '%currency%'""").param(schema).query(String.class).list();
    }
}
