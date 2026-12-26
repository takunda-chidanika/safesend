package com.safesend.wallet.service.impl;

import com.safesend.wallet.dto.AccountResponse;
import com.safesend.wallet.repository.AccountRepository;
import com.safesend.wallet.service.AccountService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AccountServiceImpl implements AccountService {

    private final AccountRepository accounts;

    AccountServiceImpl(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AccountResponse> find(UUID id) {
        return accounts.find(id).map(AccountResponse::of);
    }
}
