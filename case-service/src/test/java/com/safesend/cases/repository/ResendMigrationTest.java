package com.safesend.cases.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.cases.CaseTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** A decision that an older version saved can be sent again too. */
class ResendMigrationTest extends CaseTest {

    private static final String SCHEMA = "with_old_events";

    private final UUID before = UUID.randomUUID();
    private final UUID after = UUID.randomUUID();

    @Test
    void everyEventKnowsItsCaseWhicheverVersionSavedIt() {
        migrate("5");
        saveLikeTheOlderVersion(before);

        migrate("latest");
        // After going back to the older version, which does not know the new column.
        saveLikeTheOlderVersion(after);

        assertThat(db.sql("SELECT case_id FROM " + SCHEMA + ".outbox WHERE sent_at IS NOT NULL ORDER BY id")
                .query(UUID.class).list()).containsExactly(before, after);
    }

    private void saveLikeTheOlderVersion(UUID caseId) {
        db.sql("INSERT INTO " + SCHEMA + """
                .outbox (created_at, event_id, message_key, payload, topic, sent_at)
                VALUES (now(), gen_random_uuid(), 'key', ?, 'case.resolved', now())""")
                .param("{\"type\":\"case.resolved\",\"data\":{\"caseId\":\"" + caseId + "\"}}").update();
    }

    private static void migrate(String version) {
        Flyway.configure().locations("classpath:db/migration").schemas(SCHEMA).target(version)
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()).load().migrate();
    }
}
