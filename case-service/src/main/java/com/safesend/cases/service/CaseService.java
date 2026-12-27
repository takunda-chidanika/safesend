package com.safesend.cases.service;

import com.safesend.cases.dto.CaseListResponse;
import com.safesend.cases.dto.CaseResponse;
import com.safesend.cases.enums.CaseStatus;
import java.util.Optional;
import java.util.UUID;

public interface CaseService {

    /** The longest held payment first, at most 100. */
    CaseListResponse list(CaseStatus status);

    /**
     * Empty for an unknown case. Both results are recorded in the audit log first, with the analyst as actor.
     *
     * @throws RuntimeException if that entry cannot be saved. The case is then not shown.
     */
    Optional<CaseResponse> read(UUID analystId, UUID id);
}
