package com.safesend.cases.service;

import com.safesend.cases.dto.CaseListResponse;
import com.safesend.cases.dto.CaseResponse;
import java.util.Optional;
import java.util.UUID;

public interface CaseService {

    /** The open cases, the longest held payment first, at most 100. */
    CaseListResponse listOpen();

    /**
     * Empty for an unknown case. Both results are recorded in the audit log first, with the analyst as actor.
     *
     * @throws RuntimeException if that entry cannot be saved. The case is then not shown.
     */
    Optional<CaseResponse> read(UUID analystId, UUID id);
}
