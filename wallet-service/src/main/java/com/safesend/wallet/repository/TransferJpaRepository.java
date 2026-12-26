package com.safesend.wallet.repository;

import com.safesend.wallet.entity.TransferEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface TransferJpaRepository extends Repository<TransferEntity, UUID> {

    Optional<TransferEntity> findById(UUID id);

    @Query("""
            SELECT transfer FROM TransferEntity transfer JOIN AccountEntity sender ON sender.id = transfer.senderAccountId
            WHERE transfer.id = :id AND sender.ownerId = :userId""")
    Optional<TransferEntity> findSentBy(UUID userId, UUID id);

    boolean existsById(UUID id);

    Optional<TransferEntity> findBySenderAccountIdAndIdempotencyKey(UUID senderAccountId, String idempotencyKey);

    void save(TransferEntity transfer);
}
