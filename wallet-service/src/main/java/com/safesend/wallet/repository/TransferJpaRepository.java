package com.safesend.wallet.repository;

import com.safesend.wallet.entity.TransferEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

interface TransferJpaRepository extends Repository<TransferEntity, UUID> {

    Optional<TransferEntity> findById(UUID id);

    Optional<TransferEntity> findBySenderAccountIdAndIdempotencyKey(UUID senderAccountId, String idempotencyKey);

    void save(TransferEntity transfer);
}
