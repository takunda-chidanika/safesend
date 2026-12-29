package com.safesend.cases.dto;

import com.safesend.cases.domain.SetAsideEvent;
import com.safesend.cases.enums.EventReader;
import com.safesend.cases.enums.ReplayStatus;
import com.safesend.cases.enums.WrongEventReason;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** Names no payment and shows no content, because reading the list is not in the audit log. */
public record SetAsideEventResponse(UUID id, EventReader service,
        @Schema(description = "Where Kafka kept the event", example = "transfer.scored/3/17") String position,
        WrongEventReason reason, Instant setAsideAt, ReplayStatus status) {

    public static SetAsideEventResponse of(SetAsideEvent event) {
        return new SetAsideEventResponse(event.id(), event.service(), event.position().toString(), event.reason(),
                event.setAsideAt(), event.status());
    }
}
