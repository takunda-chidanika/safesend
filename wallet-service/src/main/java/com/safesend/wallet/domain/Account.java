package com.safesend.wallet.domain;

import com.safesend.wallet.enums.RefusalReason;
import java.util.UUID;

public record Account(UUID id, AccountNumber number, Money balance, Money reserved) {

    public Money available() {
        return balance.minus(reserved);
    }

    public Account reserve(Money amount) {
        if (available().isLessThan(amount)) {
            throw new TransferRefused(RefusalReason.INSUFFICIENT_FUNDS);
        }
        return new Account(id, number, balance, reserved.plus(amount));
    }

    /** Pays money that was reserved before. Money refuses to go below zero, so nothing else can be spent. */
    public Account pay(Money amount) {
        return new Account(id, number, balance.minus(amount), reserved.minus(amount));
    }

    public Account receive(Money amount) {
        return new Account(id, number, balance.plus(amount), reserved);
    }

    /** Makes reserved money available again. */
    public Account release(Money amount) {
        return new Account(id, number, balance, reserved.minus(amount));
    }
}
