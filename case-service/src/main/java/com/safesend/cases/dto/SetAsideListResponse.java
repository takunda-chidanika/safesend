package com.safesend.cases.dto;

import com.safesend.cases.domain.SetAsideEvent;
import java.util.List;

/** openCount counts all open ones, also those that this list does not show. hasMore says that there are others. */
public record SetAsideListResponse(List<SetAsideEventResponse> events, long openCount, boolean hasMore) {

    /** Expects one event more than the limit, if there is one. */
    public static SetAsideListResponse of(List<SetAsideEvent> found, int limit, long openCount) {
        return new SetAsideListResponse(found.stream().limit(limit).map(SetAsideEventResponse::of).toList(), openCount,
                found.size() > limit);
    }
}
