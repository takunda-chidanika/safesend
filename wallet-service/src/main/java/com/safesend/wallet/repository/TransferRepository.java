package com.safesend.wallet.repository;

import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.entity.TransferEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class TransferRepository {

    private final TransferJpaRepository rows;

    TransferRepository(TransferJpaRepository rows) {
        this.rows = rows;
    }

    public Optional<Transfer> find(UUID id) {
        return rows.findById(id).map(TransferEntity::toDomain);
    }

    /** Empty for someone else's transfer, as for an unknown one. */
    public Optional<Transfer> findSentBy(UUID userId, UUID id) {
        return rows.findSentBy(userId, id).map(TransferEntity::toDomain);
    }

    public boolean exists(UUID id) {
        return rows.existsById(id);
    }

    public Optional<Transfer> find(UUID senderAccountId, String idempotencyKey) {
        return rows.findBySenderAccountIdAndIdempotencyKey(senderAccountId, idempotencyKey).map(TransferEntity::toDomain);
    }

    public void add(Transfer transfer) {
        rows.save(new TransferEntity(transfer));
    }

    public void saveStatus(Transfer transfer) {
        rows.findById(transfer.id()).orElseThrow().setStatus(transfer.status());
    }
}
