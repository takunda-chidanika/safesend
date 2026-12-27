package com.safesend.wallet.repository;

import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.domain.ListedTransfer;
import com.safesend.wallet.domain.Money;
import com.safesend.wallet.enums.TransferDirection;
import com.safesend.wallet.enums.TransferStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ListedTransferRepository {

    /**
     * LATERAL runs the inner part once for each own account. Each half stops after the newest few in its index, so an
     * account with a long history costs no more than a new one. The recipient's half filters before it counts,
     * so nothing in the result tells that an unfinished payment exists.
     *
     * <p>The inner limits are written as (SELECT :limit) on purpose. With a plain number PostgreSQL plans for an average
     * account, expects fewer rows than the limit, and then reads and sorts the whole history of a busy one.
     */
    private static final String NEWEST = """
            SELECT listed.id, listed.direction, own.id AS account_id, other.account_number AS other_account_number,
                   listed.amount, listed.status, listed.created_at
            FROM accounts own
            CROSS JOIN LATERAL (
                (SELECT id, 'SENT' AS direction, recipient_account_id AS other_account_id, amount, status, created_at
                 FROM transfers WHERE sender_account_id = own.id
                 ORDER BY created_at DESC, id DESC LIMIT (SELECT :limit))
                UNION ALL
                (SELECT id, 'RECEIVED', sender_account_id, amount, status, created_at
                 FROM transfers WHERE recipient_account_id = own.id AND status = 'COMPLETED'
                 ORDER BY created_at DESC, id DESC LIMIT (SELECT :limit))
            ) listed
            JOIN accounts other ON other.id = listed.other_account_id
            WHERE own.owner_id = :userId
            ORDER BY listed.created_at DESC, listed.id DESC, listed.direction DESC
            LIMIT :limit""";

    private final JdbcClient sql;

    ListedTransferRepository(JdbcClient sql) {
        this.sql = sql;
    }

    /** Newest first. Sent transfers in every status, received ones only when they are completed. */
    public List<ListedTransfer> findNewest(UUID userId, int limit) {
        return sql.sql(NEWEST).param("userId", userId).param("limit", limit)
                .query((row, number) -> toDomain(row)).list();
    }

    private static ListedTransfer toDomain(ResultSet row) throws SQLException {
        return new ListedTransfer(row.getObject("id", UUID.class),
                TransferDirection.valueOf(row.getString("direction")),
                row.getObject("account_id", UUID.class),
                new AccountNumber(row.getString("other_account_number")),
                new Money(row.getBigDecimal("amount")),
                TransferStatus.valueOf(row.getString("status")),
                row.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
