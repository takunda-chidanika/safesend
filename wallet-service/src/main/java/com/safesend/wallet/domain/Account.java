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
}
