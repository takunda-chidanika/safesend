package com.safesend.wallet.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.safesend.wallet.WalletTest;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Starts from a database of the version before, with a payment in it. */
class MigrationTest extends WalletTest {

    private record Row(UUID transferId, int resends, String payload, boolean sent) { }

    @Test
    void oldEventsAndThoseOfAnOlderWalletBelongToTheirPayment() {
        db.sql("CREATE DATABASE before_resends").update();
        var database = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/before_resends"),
                POSTGRES.getUsername(), POSTGRES.getPassword());
        JdbcClient old = JdbcClient.create(database);
        Flyway.configure().dataSource(database).target("5").load().migrate();
        UUID before = UUID.randomUUID();
        UUID after = UUID.randomUUID();
        addAsTheOlderWallet(old, before);

        Flyway.configure().dataSource(database).load().migrate();
        addAsTheOlderWallet(old, after);

        assertThat(old.sql("SELECT transfer_id, resends, payload, sent_at IS NOT NULL AS sent FROM outbox ORDER BY id")
                .query(Row.class).list())
                .containsExactly(new Row(before, 0, payload(before), true), new Row(after, 0, payload(after), true));
    }

    /** The statement of the version before, which knows neither of the new columns. */
    private static void addAsTheOlderWallet(JdbcClient old, UUID transfer) {
        old.sql("""
                INSERT INTO outbox (event_id, topic, message_key, payload, created_at, sent_at)
                VALUES (?, 'transfer.requested', 'key', ?, now(), now())""")
                .params(UUID.randomUUID(), payload(transfer)).update();
    }

    /** The odd spaces show that the event itself is not rewritten. */
    private static String payload(UUID transfer) {
        return "{\"type\":  \"transfer.requested\", \"data\": {\"transferId\":\"" + transfer + "\"} }";
    }
}
