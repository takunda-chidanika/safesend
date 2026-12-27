package com.safesend.wallet.repository;

import com.safesend.wallet.entity.AccountEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface AccountJpaRepository extends Repository<AccountEntity, UUID> {

    Optional<AccountEntity> findById(UUID id);

    Optional<AccountEntity> findByIdAndOwnerId(UUID id, UUID ownerId);

    List<AccountEntity> findByOwnerIdOrderByAccountNumber(UUID ownerId);

    boolean existsById(UUID id);

    Optional<AccountEntity> findByAccountNumber(String accountNumber);

    /**
     * NO KEY, because saving a transfer also touches the recipient's row to check that it exists. With a plain
     * FOR UPDATE, two customers paying each other at the same moment would deadlock.
     */
    @Query(value = "SELECT * FROM accounts WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<AccountEntity> lockById(UUID id);

    @Query(value = "SELECT * FROM accounts WHERE id = :id AND owner_id = :ownerId FOR NO KEY UPDATE", nativeQuery = true)
    Optional<AccountEntity> lockByIdAndOwnerId(UUID id, UUID ownerId);
}
