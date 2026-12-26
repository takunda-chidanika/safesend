package com.safesend.wallet.service;

import com.safesend.wallet.dto.AccountResponse;
import java.util.Optional;
import java.util.UUID;

public interface AccountService {

    Optional<AccountResponse> find(UUID id);
}
