package com.safesend.cases.repository;

import com.safesend.cases.domain.OutboxEvent;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Supplier;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Repository;

/**
 * The unsent events, for one relay at a time across all copies of this service.
 *
 * <p>Keeps its own connection outside the pool, because PostgreSQL ties the advisory lock to the connection that took
 * it. Reading and marking use that same connection, so a copy that lost the lock cannot mark anything.
 */
@Repository
public class OutboxQueue implements AutoCloseable {

    /** Any fixed number works, as long as every copy uses the same one and nothing else does. */
    private static final long RELAY_LOCK = 7_233_733_602L;

    private final SingleConnectionDataSource connection;
    private final JdbcClient sql;

    public OutboxQueue(JdbcConnectionDetails database) {
        connection = new SingleConnectionDataSource(database.getJdbcUrl(), database.getUsername(),
                database.getPassword(), true);
        connection.setConnectionProperties(noticeDeadConnections());
        sql = JdbcClient.create(connection);
    }

    /**
     * The oldest unsent event. Empty when there is none, or when another copy is the active relay. Asking for the
     * lock again on the connection that holds it succeeds, so each call proves that it is still held.
     */
    public Optional<OutboxEvent> nextUnsent() {
        return onOneConnection(() -> {
            boolean active = sql.sql("SELECT pg_try_advisory_lock(?)").param(RELAY_LOCK).query(Boolean.class).single();
            if (!active) {
                return Optional.empty();
            }
            return sql.sql("""
                    SELECT id, event_id, topic, message_key, payload FROM outbox
                    WHERE sent_at IS NULL ORDER BY id LIMIT 1""").query(OutboxEvent.class).optional();
        });
    }

    /** Fails if the connection, and so the lock, was lost since {@link #nextUnsent()}. */
    public void markSent(long id) {
        onOneConnection(() -> sql.sql("UPDATE outbox SET sent_at = now() WHERE id = ?").param(id).update());
    }

    @Override
    public void close() {
        connection.close();
    }

    /** After any error the connection is dropped, and the lock with it. The next call competes for it again. */
    private <T> T onOneConnection(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException e) {
            connection.resetConnection();
            throw e;
        }
    }

    /** Seconds. Without these, a service or database that vanishes without closing could block the relay for hours. */
    private static Properties noticeDeadConnections() {
        var properties = new Properties();
        properties.setProperty("ApplicationName", "cases-outbox-relay");
        properties.setProperty("connectTimeout", "5");
        properties.setProperty("socketTimeout", "10");
        properties.setProperty("options",
                "-c tcp_keepalives_idle=10 -c tcp_keepalives_interval=5 -c tcp_keepalives_count=3");
        return properties;
    }
}
