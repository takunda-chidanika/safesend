package com.safesend.wallet.service;

import com.safesend.wallet.dto.TransferListResponse;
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
    TransferResponse request(UUID userId, TransferRequest request, String idempotencyKey);

    /** Empty for an unknown transfer, and for one that someone else sent. That one is also recorded in the audit log. */
    Optional<TransferResponse> find(UUID userId, UUID id);

    /**
     * The newest 20 transfers of this user. A received one appears only once it is completed, at the time the money
     * arrived. Otherwise the recipient would learn that a payment is being checked, was held, or was refused.
     */
    TransferListResponse listNewest(UUID userId);
}
