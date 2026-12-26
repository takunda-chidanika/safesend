package com.safesend.wallet.service;

import com.safesend.wallet.dto.AccountResponse;
import java.util.Optional;
import java.util.UUID;

public interface AccountService {

    /** Empty for an unknown account, and for someone else's. That one is also recorded in the audit log. */
    Optional<AccountResponse> find(UUID userId, UUID id);
}
