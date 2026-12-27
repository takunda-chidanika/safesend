package com.safesend.cases.dto;

import com.safesend.cases.domain.ReviewCase;
import java.util.List;

/** hasMore says that there are cases that this list does not show. */
public record CaseListResponse(List<CaseSummary> cases, boolean hasMore) {

    /** Expects one case more than the limit, if there is one. */
    public static CaseListResponse of(List<ReviewCase> found, int limit) {
        return new CaseListResponse(found.stream().limit(limit).map(CaseSummary::of).toList(), found.size() > limit);
    }
}
