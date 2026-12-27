package com.safesend.cases.service;

import com.safesend.cases.dto.CaseResponse;
import com.safesend.cases.dto.ResolveRequest;
import java.util.UUID;

public interface CaseResolutionService {

    /**
     * Saves the analyst's decision, which is final, and tells the wallet through Kafka later. The same analyst sending
     * the same decision and note again gets the same answer, and nothing else happens.
     *
     * @throws com.safesend.cases.domain.InvalidNote if the note cannot be kept
     * @throws com.safesend.cases.domain.CaseRefused if the case is unknown or already decided. Nothing is changed.
     */
    CaseResponse resolve(UUID analystId, UUID id, ResolveRequest request);
}
