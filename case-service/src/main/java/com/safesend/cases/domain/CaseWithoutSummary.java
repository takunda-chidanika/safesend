package com.safesend.cases.domain;

import java.util.UUID;

/** Only the IDs, so that a stored case that cannot be read does not keep the others from getting a summary. */
public record CaseWithoutSummary(UUID caseId, UUID transferId) { }
