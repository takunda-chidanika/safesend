package com.safesend.cases.domain;

import java.time.Instant;
import java.util.UUID;

/** Who decided about a case, and when. The note is kept apart, because few places may see it. */
public record CaseDecision(UUID analystId, Instant decidedAt) { }
