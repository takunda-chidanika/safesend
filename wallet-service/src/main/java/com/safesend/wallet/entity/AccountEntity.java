package com.safesend.wallet.entity;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.domain.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "accounts")
public class AccountEntity {

    @Id
    private UUID id;

    /** Used only in queries, which ask for the account of one owner. */
    @Column(updatable = false)
    private UUID ownerId;

    @Column(updatable = false)
    private String accountNumber;

    private BigDecimal balance;
    private BigDecimal reserved;

    protected AccountEntity() { }

    public Account toDomain() {
        return new Account(id, new AccountNumber(accountNumber), new Money(balance), new Money(reserved));
    }

    public void setMoney(Money balance, Money reserved) {
        this.balance = balance.amount();
        this.reserved = reserved.amount();
    }
}
