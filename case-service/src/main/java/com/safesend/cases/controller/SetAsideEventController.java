package com.safesend.cases.controller;

import com.safesend.cases.dto.SetAsideEventResponse;
import com.safesend.cases.dto.SetAsideListResponse;
import com.safesend.cases.service.SetAsideEventService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ApiResponse(responseCode = "400", description = "Invalid input or unknown API version", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "No valid access token", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "Not an analyst, or also a customer", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Something went wrong", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "The token cannot be checked right now", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@SecurityRequirement(name = "token")
@RequestMapping(path = "/api/set-aside-events", version = "1")
class SetAsideEventController {

    private final SetAsideEventService events;

    SetAsideEventController(SetAsideEventService events) {
        this.events = events;
    }

    @ResponseStatus(HttpStatus.OK)
    @GetMapping
    SetAsideListResponse list() {
        return events.list();
    }

    /** 202, because the event leaves a moment later, or when Kafka is back. */
    @ApiResponse(responseCode = "404", description = "Unknown event", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PostMapping("/{id}/replay")
    SetAsideEventResponse replay(@AuthenticationPrincipal Jwt analyst, @PathVariable UUID id) {
        return events.requestReplay(UUID.fromString(analyst.getSubject()), id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found"));
    }
}
