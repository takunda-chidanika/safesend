package com.safesend.cases.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.safesend.cases.enums.DecidedBy;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HeldPaymentTest {

    private static final UUID TRANSFER = UUID.randomUUID();
    private static final UUID SENDER = UUID.randomUUID();
    private static final UUID RECIPIENT = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "5000.00", "9999999999999.99"})
    void keepsMoneyExactly(String amount) {
        assertThat(new Money(new BigDecimal(amount))).hasToString(amount);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.00", "-0.01", "1", "1.0", "1.000", "10000000000000.00", "1E+2"})
    void refusesWhatIsNoAmountOfMoney(String amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Money(new BigDecimal(amount)));
    }

    @Test
    void theOrderOfTheReasonsMeansNothingButEveryOtherDetailCounts() {
        HeldPayment payment = held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, "A", "B");

        assertThat(List.of(held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, "B", "A")))
                .allMatch(payment::hasSameDetailsAs);
        assertThat(List.of(held(UUID.randomUUID(), SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, UUID.randomUUID(), RECIPIENT, "10.00", 50, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, UUID.randomUUID(), "10.00", 50, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.01", 50, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.00", 51, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.00", null, DecidedBy.NEW, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.OLD, "A", "B"),
                held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, "A")))
                .noneMatch(payment::hasSameDetailsAs);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "1A", "A B", "A\n", "A-B", "A23456789012345678901234567890123456789012345678901"})
    void refusesAReasonThatIsNoCode(String reason) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW, reason));
    }

    @Test
    void refusesAHeldPaymentThatCannotExist() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> held(TRANSFER, SENDER, SENDER, "10.00", 50, DecidedBy.NEW, "A"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> held(TRANSFER, SENDER, RECIPIENT, "10.00", -1, DecidedBy.NEW, "A"));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> held(TRANSFER, SENDER, RECIPIENT, "10.00", 50, DecidedBy.NEW));
    }

    private static HeldPayment held(UUID transfer, UUID sender, UUID recipient, String amount, Integer score,
            DecidedBy decidedBy, String... reasons) {
        return new HeldPayment(transfer, sender, recipient, new Money(new BigDecimal(amount)), Optional.ofNullable(score),
                List.of(reasons), decidedBy);
    }
}
