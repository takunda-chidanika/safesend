package com.safesend.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.enums.TransferStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyRulesTest {

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "1.0", "1.000", "1e3", "10000000000000.00"})
    void moneyNeedsTwoDecimalsAndAllowedSize(String amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Money(new BigDecimal(amount)));
    }

    @Test
    void availableIsBalanceMinusReserved() {
        assertThat(account("100.00", "30.00").available()).isEqualTo(money("70.00"));
    }

    @Test
    void reservesExactlyWhatIsAvailable() {
        Account account = account("100.00", "30.00").reserve(money("70.00"));

        assertThat(account.reserved()).isEqualTo(money("100.00"));
        assertThat(account.balance()).isEqualTo(money("100.00"));
    }

    @Test
    void refusesOneCentMoreThanAvailable() {
        assertThatExceptionOfType(TransferRefused.class)
                .isThrownBy(() -> account("100.00", "30.00").reserve(money("70.01")))
                .satisfies(refused -> assertThat(refused.reason()).isEqualTo(RefusalReason.INSUFFICIENT_FUNDS));
    }

    @Test
    void payingTakesTheMoneyFromBalanceAndReservation() {
        Account account = account("100.00", "30.00").pay(money("10.00"));

        assertThat(account.balance()).isEqualTo(money("90.00"));
        assertThat(account.reserved()).isEqualTo(money("20.00"));
    }

    @Test
    void releasingMakesTheMoneyAvailableAgain() {
        Account account = account("100.00", "30.00").release(money("30.00"));

        assertThat(account.balance()).isEqualTo(money("100.00"));
        assertThat(account.available()).isEqualTo(money("100.00"));
    }

    @Test
    void receivingAddsToTheBalanceOnly() {
        Account account = account("100.00", "30.00").receive(money("0.01"));

        assertThat(account.balance()).isEqualTo(money("100.01"));
        assertThat(account.reserved()).isEqualTo(money("30.00"));
    }

    @Test
    void onlyReservedMoneyCanBePaidOrReleased() {
        assertThatIllegalArgumentException().isThrownBy(() -> account("100.00", "30.00").pay(money("30.01")));
        assertThatIllegalArgumentException().isThrownBy(() -> account("100.00", "30.00").release(money("30.01")));
    }

    @Test
    void aBalanceCannotGrowPastItsLimit() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> account("9999999999999.99", "0.00").receive(money("0.01")));
    }

    @Test
    void onlyAPendingTransferCanBeDecided() {
        Transfer pending = Transfer.request(UUID.randomUUID(), UUID.randomUUID(), money("1.00"), "key", Instant.now());
        List<Transfer> decided = List.of(pending.complete(), pending.reject(), pending.holdForReview());

        assertThat(decided).extracting(Transfer::status)
                .containsExactly(TransferStatus.COMPLETED, TransferStatus.REJECTED, TransferStatus.IN_REVIEW);
        assertThat(decided).allSatisfy(transfer -> {
            assertThatIllegalStateException().isThrownBy(transfer::complete);
            assertThatIllegalStateException().isThrownBy(transfer::reject);
            assertThatIllegalStateException().isThrownBy(transfer::holdForReview);
        });
    }

    @Test
    void transferNeedsAnAmountAndTwoAccounts() {
        UUID sender = UUID.randomUUID();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Transfer.request(sender, UUID.randomUUID(), money("0.00"), "key", Instant.now()));
        assertThatExceptionOfType(TransferRefused.class)
                .isThrownBy(() -> Transfer.request(sender, sender, money("1.00"), "key", Instant.now()))
                .satisfies(refused -> assertThat(refused.reason()).isEqualTo(RefusalReason.SAME_ACCOUNT));
    }

    @Test
    void accountNumberShowsOnlyItsLastFourDigits() {
        assertThat(new AccountNumber("1000000002")).hasToString("******0002");
        assertThat(account("1.00", "0.00").toString()).doesNotContain("1000000001");
    }

    private static Account account(String balance, String reserved) {
        return new Account(UUID.randomUUID(), new AccountNumber("1000000001"), money(balance), money(reserved));
    }

    private static Money money(String amount) {
        return new Money(new BigDecimal(amount));
    }
}
