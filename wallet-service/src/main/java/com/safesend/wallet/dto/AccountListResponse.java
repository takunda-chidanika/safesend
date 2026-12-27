package com.safesend.wallet.dto;

import com.safesend.wallet.domain.Account;
import java.util.List;

public record AccountListResponse(List<AccountResponse> accounts) {

    public static AccountListResponse of(List<Account> accounts) {
        return new AccountListResponse(accounts.stream().map(AccountResponse::of).toList());
    }
}
