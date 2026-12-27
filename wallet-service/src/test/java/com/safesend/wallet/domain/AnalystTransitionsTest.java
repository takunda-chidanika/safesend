package com.safesend.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.safesend.wallet.enums.TransferStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What only fraud may do is in {@link MoneyRulesTest}. */
class AnalystTransitionsTest {

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"PENDING", "IN_REVIEW"})
    void anAnalystDecidesAboutATransferThatIsNotFinished(TransferStatus status) {
        Transfer transfer = transfer(status);

        assertThat(transfer.isFinished()).isFalse();
        assertThat(transfer.approveByAnalyst().status()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(transfer.rejectByAnalyst().status()).isEqualTo(TransferStatus.REJECTED);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = {"COMPLETED", "REJECTED"})
    void nobodyChangesAFinishedTransfer(TransferStatus status) {
        Transfer transfer = transfer(status);

        assertThat(transfer.isFinished()).isTrue();
        assertThatIllegalStateException().isThrownBy(transfer::approveByAnalyst);
        assertThatIllegalStateException().isThrownBy(transfer::rejectByAnalyst);
    }

    private static Transfer transfer(TransferStatus status) {
        return new Transfer(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new Money(new BigDecimal("1.00")),
                status, "key", Instant.now());
    }
}
