package com.safesend.wallet.dto;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.Money;
import java.util.UUID;

public record AccountResponse(UUID id, String accountNumber, String balance, String reserved, String available,
        String currency) {

    public static AccountResponse of(Account account) {
        return new AccountResponse(account.id(), account.number().toString(), account.balance().toString(),
                account.reserved().toString(), account.available().toString(), Money.CURRENCY);
    }
}
