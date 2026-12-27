package com.safesend.cases.dto;

import com.safesend.cases.enums.Resolution;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** What a note may hold is a rule of {@link com.safesend.cases.domain.CaseNote}. */
public record ResolveRequest(
        @Schema(example = "APPROVE")
        @NotNull @Pattern(regexp = "APPROVE|REJECT", message = "must be APPROVE or REJECT") String decision,
        @Schema(description = "1 to 500 characters, without account numbers", example = "The customer confirmed it by phone")
        @NotNull String note) {

    public Resolution resolution() {
        return Resolution.valueOf(decision);
    }

    /** Without the note, so that it cannot reach the log by accident. */
    @Override
    public String toString() {
        return "ResolveRequest";
    }
}
