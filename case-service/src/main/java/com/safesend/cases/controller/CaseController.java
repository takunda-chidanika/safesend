package com.safesend.cases.controller;

import com.safesend.cases.dto.CaseListResponse;
import com.safesend.cases.dto.CaseResponse;
import com.safesend.cases.dto.ResolveRequest;
import com.safesend.cases.service.CaseResolutionService;
import com.safesend.cases.service.CaseService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
@RequestMapping(path = "/api/cases", version = "1")
class CaseController {

    private final CaseService cases;
    private final CaseResolutionService resolutions;

    CaseController(CaseService cases, CaseResolutionService resolutions) {
        this.cases = cases;
        this.resolutions = resolutions;
    }

    @ResponseStatus(HttpStatus.OK)
    @GetMapping
    CaseListResponse list(@RequestParam @Pattern(regexp = "OPEN", message = "must be OPEN") String status) {
        return cases.listOpen();
    }

    @ApiResponse(responseCode = "404", description = "Unknown case", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ResponseStatus(HttpStatus.OK)
    @GetMapping("/{id}")
    CaseResponse read(@AuthenticationPrincipal Jwt analyst, @PathVariable UUID id) {
        return cases.read(id(analyst), id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Case not found"));
    }

    @ApiResponse(responseCode = "404", description = "Unknown case", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "The case was already decided", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ResponseStatus(HttpStatus.OK)
    @PostMapping("/{id}/resolve")
    CaseResponse resolve(@AuthenticationPrincipal Jwt analyst, @PathVariable UUID id,
            @Valid @RequestBody ResolveRequest request) {
        return resolutions.resolve(id(analyst), id, request);
    }

    /** The only source of the user ID. One from a header or body would be a claim, not a fact. */
    private static UUID id(Jwt analyst) {
        return UUID.fromString(analyst.getSubject());
    }
}
