package com.safesend.wallet.repository;

import com.safesend.wallet.domain.ResendWaits;
import com.safesend.wallet.domain.ResentTransfer;
import java.time.Duration;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Finds payments that wait too long, and hands their first event to the relay again. */
@Repository
public class WaitingTransferRepository {

    /**
     * An empty sent_at never matches, so an event that still waits for Kafka is left alone. SKIP LOCKED leaves out what
     * another wallet is sending again or settling at this moment, so the job never waits for them. A settlement can wait
     * for the job, until its short transaction ends. The time is PostgreSQL's, like the one in sent_at.
     */
    private static final String MARK_UNSENT = """
            WITH due AS (
                SELECT event.id, transfer.status
                FROM transfers transfer JOIN outbox event ON event.transfer_id = transfer.id
                WHERE transfer.status IN ('PENDING', 'IN_REVIEW') AND event.topic = 'transfer.requested'
                  AND event.sent_at <= now() - make_interval(secs => CASE
                      WHEN event.resends > 0 THEN :again
                      WHEN transfer.status = 'PENDING' THEN :pending
                      ELSE :inReview END)
                ORDER BY event.sent_at LIMIT :limit
                FOR UPDATE SKIP LOCKED)
            UPDATE outbox event SET sent_at = NULL, resends = event.resends + 1
            FROM due WHERE event.id = due.id
            RETURNING event.transfer_id, (event.payload::jsonb ->> 'correlationId')::uuid AS correlation_id,
                event.resends, due.status""";

    private final JdbcClient sql;

    WaitingTransferRepository(JdbcClient sql) {
        this.sql = sql;
    }

    /** The longest waiting first. Refuses to run without the caller's transaction, which also saves the audit entries. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ResentTransfer> markUnsent(ResendWaits waits, int limit) {
        return sql.sql(MARK_UNSENT).param("pending", seconds(waits.pending())).param("inReview", seconds(waits.inReview()))
                .param("again", seconds(waits.again())).param("limit", limit).query(ResentTransfer.class).list();
    }

    private static double seconds(Duration wait) {
        return wait.toMillis() / 1000.0;
    }
}
