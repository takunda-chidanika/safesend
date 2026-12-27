package com.safesend.wallet.dto;

import com.safesend.wallet.domain.AccountNumber;
import com.safesend.wallet.domain.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.UUID;

public record TransferRequest(
        @Schema(example = "11111111-1111-4111-8111-111111111111")
        @NotNull UUID senderAccountId,
        @Schema(example = "1000000002")
        @NotNull @Pattern(regexp = "[0-9]{10}", message = "must have 10 digits") String recipientAccountNumber,
        @Schema(example = "100.00")
        @NotNull @Pattern(regexp = AMOUNT, message = "must be above zero with two decimals, such as 100.00") String amount,
        @Schema(example = Money.CURRENCY)
        @NotNull @Pattern(regexp = Money.CURRENCY, message = "must be " + Money.CURRENCY) String currency) {

    /** The same amounts as contracts/transfer.requested.v1.schema.json. */
    private static final String AMOUNT = "(?!0[.]00)(0|[1-9][0-9]{0,12})[.][0-9]{2}";

    public Money money() {
        return new Money(new BigDecimal(amount));
    }

    public AccountNumber recipientNumber() {
        return new AccountNumber(recipientAccountNumber);
    }

    @Override
    public String toString() {
        return "TransferRequest from " + senderAccountId;
    }
}
