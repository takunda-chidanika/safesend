package com.safesend.wallet.repository;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.entity.AccountEntity;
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

    public Optional<Account> find(AccountNumber number) {
        return rows.findByAccountNumber(number.value()).map(AccountEntity::toDomain);
    }

    /** Waits for any other payment from this account, then keeps the row locked until the transaction ends. */
    public Optional<Account> lock(UUID id) {
        return rows.lockById(id).map(AccountEntity::toDomain);
    }

    /** Saves the balance and the reservation. Only for an account that this transaction has locked. */
    public void save(Account account) {
        rows.findById(account.id()).orElseThrow().setMoney(account.balance(), account.reserved());
    }
}
