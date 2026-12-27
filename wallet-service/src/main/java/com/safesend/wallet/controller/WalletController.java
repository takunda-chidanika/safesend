package com.safesend.wallet.controller;

import com.safesend.wallet.dto.AccountListResponse;
import com.safesend.wallet.dto.AccountResponse;
import com.safesend.wallet.dto.TransferListResponse;
import com.safesend.wallet.dto.TransferRequest;
import com.safesend.wallet.dto.TransferResponse;
import com.safesend.wallet.service.AccountService;
import com.safesend.wallet.service.TransferService;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ApiResponse(responseCode = "400", description = "Invalid input or unknown API version", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "No valid access token", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The role customer is missing", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Something went wrong, a retry with the same key is safe", content =
        @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "The token cannot be checked right now", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@SecurityRequirement(name = "token")
@RequestMapping(path = "/api", version = "1")
class WalletController {

    private final TransferService transfers;
    private final AccountService accounts;

    WalletController(TransferService transfers, AccountService accounts) {
        this.transfers = transfers;
        this.accounts = accounts;
    }

    @ApiResponse(responseCode = "404", description = "Not found, or it belongs to someone else", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "The key was used for a different payment", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Not enough money, or the same account twice", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.ACCEPTED)
    TransferResponse requestTransfer(
            @AuthenticationPrincipal Jwt user,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        return transfers.request(id(user), request, idempotencyKey);
    }

    @ResponseStatus(HttpStatus.OK)
    @GetMapping("/transfers")
    TransferListResponse newestTransfers(@AuthenticationPrincipal Jwt user) {
        return transfers.listNewest(id(user));
    }

    @ApiResponse(responseCode = "404", description = "Not found, or it belongs to someone else", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ResponseStatus(HttpStatus.OK)
    @GetMapping("/transfers/{id}")
    TransferResponse transfer(@AuthenticationPrincipal Jwt user, @PathVariable UUID id) {
        return transfers.find(id(user), id).orElseThrow(() -> notFound("Transfer not found"));
    }

    @ResponseStatus(HttpStatus.OK)
    @GetMapping("/accounts")
    AccountListResponse ownAccounts(@AuthenticationPrincipal Jwt user) {
        return accounts.list(id(user));
    }

    @ApiResponse(responseCode = "404", description = "Not found, or it belongs to someone else", content = @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ResponseStatus(HttpStatus.OK)
    @GetMapping("/accounts/{id}")
    AccountResponse account(@AuthenticationPrincipal Jwt user, @PathVariable UUID id) {
        return accounts.find(id(user), id).orElseThrow(() -> notFound("Account not found"));
    }

    /** The only source of the user ID. One from a header or body would be a claim, not a fact. */
    private static UUID id(Jwt user) {
        return UUID.fromString(user.getSubject());
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
