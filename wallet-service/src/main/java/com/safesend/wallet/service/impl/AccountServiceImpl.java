package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AuditEntry;
import com.safesend.wallet.dto.AccountListResponse;
import com.safesend.wallet.dto.AccountResponse;
import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.repository.AccountRepository;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.service.AccountService;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class AccountServiceImpl implements AccountService {

    private static final String ACTION = "READ_ACCOUNT";

    private final AccountRepository accounts;
    private final AuditLogRepository auditLog;

    AccountServiceImpl(AccountRepository accounts, AuditLogRepository auditLog) {
        this.accounts = accounts;
        this.auditLog = auditLog;
    }

    @Override
    public Optional<AccountResponse> find(UUID userId, UUID id) {
        Optional<Account> own = accounts.findOwned(id, userId);
        if (own.isEmpty() && accounts.exists(id)) {
            auditLog.add(AuditEntry.refused(userId, ACTION, "ACCOUNT", id, RefusalReason.NOT_OWNER, UUID.randomUUID()));
        }
        return own.map(AccountResponse::of);
    }

    @Override
    public AccountListResponse list(UUID userId) {
        return AccountListResponse.of(accounts.findAllOwned(userId));
    }
}
