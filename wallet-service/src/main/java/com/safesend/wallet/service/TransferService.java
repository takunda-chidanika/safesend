package com.safesend.wallet.service;

import com.safesend.wallet.dto.TransferRequest;
import com.safesend.wallet.dto.TransferResponse;
import java.util.Optional;
import java.util.UUID;

public interface TransferService {

    /**
     * Reserves the money and saves the transfer as PENDING. The money moves later, after the fraud decision. The same
     * key with the same details returns the first transfer.
     *
     * @throws com.safesend.wallet.domain.TransferRefused if a business rule says no. Nothing is changed.
     */
    TransferResponse request(TransferRequest request, String idempotencyKey);

    Optional<TransferResponse> find(UUID id);
}
