package com.safesend.cases.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.domain.WrongEvent;
import com.safesend.cases.enums.DecidedBy;
import com.safesend.cases.enums.WrongEventReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CaseOpeningServiceTest extends CaseTest {

    private static final Instant HELD_SINCE = Instant.parse("2026-12-27T08:00:00Z");

    @Autowired
    private CaseOpeningService cases;

    private final UUID event = UUID.randomUUID();
    private final HeldPayment payment = payment("5000.00");

    @Test
    void opensACaseWithItsAuditEntry() {
        UUID correlation = UUID.randomUUID();
        cases.open(new ReviewRequest(event, correlation, HELD_SINCE, payment));

        assertThat(db.sql("SELECT status || ' ' || amount || ' ' || currency FROM cases WHERE transfer_id = ?")
                .param(payment.transferId()).query(String.class).single()).isEqualTo("OPEN 5000.00 USD");
        assertThat(db.sql("""
                SELECT actor || ' ' || action || ' ' || entity_type || ' ' || outcome FROM audit_log
                JOIN cases ON cases.id = entity_id WHERE audit_log.correlation_id = ?""")
                .param(correlation).query(String.class).list()).containsExactly("fraud-service OPEN_CASE CASE OPENED");
    }

    @Test
    void theSameEventTenTimesAtOnceOpensOneCase() throws Exception {
        together(Collections.nCopies(10, opening(event, payment)));

        assertOneCaseAndNineRepeats();
    }

    @Test
    void tenEventsForOneTransferAtOnceOpenOneCase() throws Exception {
        together(IntStream.range(0, 10).mapToObj(i -> opening(UUID.randomUUID(), payment)).toList());

        assertOneCaseAndNineRepeats();
    }

    @Test
    void oneEventIdForTenTransfersAtOnceOpensOneCaseAndNineErrors() throws Exception {
        List<HeldPayment> payments = IntStream.range(0, 10).mapToObj(i -> payment("5000.00")).toList();
        List<Callable<Boolean>> calls = payments.stream().<Callable<Boolean>>map(each -> () -> {
            try {
                return opening(event, each).call();
            } catch (WrongEvent e) {
                return false;
            }
        }).toList();

        assertThat(together(calls)).containsOnlyOnce(true);
        assertThat(payments.stream().mapToInt(each -> casesFor(each.transferId())).sum()).isEqualTo(1);
    }

    @Test
    void refusesTheSameTransferWithOtherDetailsAndRemembersNothing() {
        cases.open(new ReviewRequest(event, UUID.randomUUID(), HELD_SINCE, payment));
        var other = new HeldPayment(payment.transferId(), payment.senderAccountId(), payment.recipientAccountId(),
                new Money(new BigDecimal("5000.01")), payment.score(), payment.reasons(), payment.decidedBy());
        UUID secondEvent = UUID.randomUUID();

        assertRefused(event, other, WrongEventReason.DETAILS_DO_NOT_MATCH, "other details");
        assertRefused(secondEvent, other, WrongEventReason.DETAILS_DO_NOT_MATCH, "other details");

        assertThat(openings(payment.transferId())).containsExactly("OPENED");
        assertThat(isRemembered(secondEvent)).isFalse();
    }

    /** Also when that other transfer already has its own case, so that it would look like a harmless repeat. */
    @Test
    void refusesAnEventIdThatWasUsedForAnotherTransfer() {
        cases.open(new ReviewRequest(event, UUID.randomUUID(), HELD_SINCE, payment));
        HeldPayment unknown = payment("5000.00");
        HeldPayment known = payment("5000.00");
        cases.open(new ReviewRequest(UUID.randomUUID(), UUID.randomUUID(), HELD_SINCE, known));

        assertRefused(event, unknown, WrongEventReason.EVENT_ID_REUSED, "another transfer");
        assertRefused(event, known, WrongEventReason.EVENT_ID_REUSED, "another transfer");

        assertThat(casesFor(unknown.transferId())).isZero();
        assertThat(openings(known.transferId())).containsExactly("OPENED");
    }

    @Test
    void opensNothingThatItCannotRecord() {
        whileTheAuditLogAcceptsOnly("outcome <> 'OPENED'", () ->
                assertThatThrownBy(() -> cases.open(new ReviewRequest(event, UUID.randomUUID(), HELD_SINCE, payment)))
                        .hasStackTraceContaining("broken"));
        assertThat(casesFor(payment.transferId())).isZero();
        assertThat(isRemembered(event)).isFalse();

        cases.open(new ReviewRequest(event, UUID.randomUUID(), HELD_SINCE, payment));
        assertThat(openings(payment.transferId())).containsExactly("OPENED");
    }

    private Callable<Boolean> opening(UUID eventId, HeldPayment held) {
        return () -> {
            cases.open(new ReviewRequest(eventId, UUID.randomUUID(), HELD_SINCE, held));
            return true;
        };
    }

    private void assertOneCaseAndNineRepeats() {
        assertThat(casesFor(payment.transferId())).isEqualTo(1);
        assertThat(openings(payment.transferId())).hasSize(10).startsWith("OPENED").containsOnlyOnce("OPENED")
                .containsOnly("OPENED", "REPLAYED");
    }

    private void assertRefused(UUID eventId, HeldPayment held, WrongEventReason reason, String message) {
        assertThatThrownBy(() -> cases.open(new ReviewRequest(eventId, UUID.randomUUID(), HELD_SINCE, held)))
                .isInstanceOfSatisfying(WrongEvent.class, wrong -> assertThat(wrong.reason()).isEqualTo(reason))
                .hasMessageContaining(message)
                .hasMessageNotContaining(held.transferId().toString());
    }

    private boolean isRemembered(UUID eventId) {
        return db.sql("SELECT count(*) FROM processed_events WHERE event_id = ?").param(eventId)
                .query(Integer.class).single() == 1;
    }

    private static HeldPayment payment(String amount) {
        return new HeldPayment(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new Money(new BigDecimal(amount)),
                Optional.empty(), List.of("AMOUNT_AT_OR_OVER_LIMIT"), DecidedBy.OLD);
    }
}
