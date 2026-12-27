package com.safesend.wallet.repository;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.entity.AccountEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private final AccountJpaRepository rows;

    AccountRepository(AccountJpaRepository rows) {
        this.rows = rows;
    }

    public Optional<Account> find(UUID id) {
        return rows.findById(id).map(AccountEntity::toDomain);
    }

    /** Empty for someone else's account, as for an unknown one. */
    public Optional<Account> findOwned(UUID id, UUID ownerId) {
        return rows.findByIdAndOwnerId(id, ownerId).map(AccountEntity::toDomain);
    }

    /** Ordered by account number. */
    public List<Account> findAllOwned(UUID ownerId) {
        return rows.findByOwnerIdOrderByAccountNumber(ownerId).stream().map(AccountEntity::toDomain).toList();
    }

    public boolean exists(UUID id) {
        return rows.existsById(id);
    }

    public Optional<Account> find(AccountNumber number) {
        return rows.findByAccountNumber(number.value()).map(AccountEntity::toDomain);
    }

    /** Waits for any other payment from this account, then keeps the row locked until the transaction ends. */
    public Optional<Account> lock(UUID id) {
        return rows.lockById(id).map(AccountEntity::toDomain);
    }

    /** Like {@link #lock}, for a customer's request. Someone else's account is neither locked nor waited for. */
    public Optional<Account> lockOwned(UUID id, UUID ownerId) {
        return rows.lockByIdAndOwnerId(id, ownerId).map(AccountEntity::toDomain);
    }

    /** Saves the balance and the reservation. Only for an account that this transaction has locked. */
    public void save(Account account) {
        rows.findById(account.id()).orElseThrow().setMoney(account.balance(), account.reserved());
    }
}
