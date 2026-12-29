package com.safesend.cases.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.safesend.cases.CaseTest;
import com.safesend.cases.domain.HeldPayment;
import com.safesend.cases.domain.Money;
import com.safesend.cases.domain.ReviewRequest;
import com.safesend.cases.enums.DecidedBy;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Fraud repeats its event because the wallet still waits. If the case was decided long ago, the decision was lost. */
class ResendDecisionTest extends CaseTest {

    private static final String RESENT = "case-service RESEND_DECISION CASE RESENT";
    private static final String REPLAYED = "fraud-service OPEN_CASE CASE REPLAYED";

    @Autowired
    private CaseOpeningService cases;

    private final HeldPayment payment = new HeldPayment(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            new Money(new BigDecimal("5000.00")), Optional.empty(), List.of("AMOUNT_AT_OR_OVER_LIMIT"), DecidedBy.OLD);
    private final UUID correlation = UUID.randomUUID();
    private final ReviewRequest event = new ReviewRequest(UUID.randomUUID(), correlation, Instant.now(), payment);
    private UUID id;

    @BeforeEach
    void openACase() {
        cases.open(event);
        id = db.sql("SELECT id FROM cases WHERE transfer_id = ?").param(payment.transferId()).query(UUID.class).single();
    }

    @Test
    void aRepeatForAnOpenCaseSendsNothing() {
        cases.open(event);

        assertThat(events(id)).isEmpty();
        assertThat(entries()).doesNotContain(RESENT);
    }

    @Test
    void aDecisionThatWasSentJustNowIsNotSentAgain() {
        decideAndSend("59 minutes");

        cases.open(event);

        assertThat(isUnsent()).isFalse();
        assertThat(entries()).doesNotContain(RESENT);
    }

    @Test
    void aDecisionThatWasSentLongAgoIsSentAgainAsTheSameEvent() {
        decideAndSend("61 minutes");
        List<String> before = events(id);

        cases.open(event);

        assertThat(isUnsent()).isTrue();
        assertThat(events(id)).isEqualTo(before).hasSize(1);
        assertThat(entries()).endsWith(REPLAYED, RESENT).containsOnlyOnce(RESENT);
        assertThat(status(id)).isEqualTo("APPROVED");
    }

    /** Fraud's repeat may carry another correlation ID. The entry belongs to the payment, like all others about it. */
    @Test
    void theEntryHasThePaymentsOwnCorrelationId() {
        decideAndSend("2 hours");

        cases.open(new ReviewRequest(UUID.randomUUID(), UUID.randomUUID(), Instant.now(), payment));

        assertThat(entries()).containsOnlyOnce(RESENT);
    }

    /** It is not lost, but still waits in the outbox, for example because Kafka is down. */
    @Test
    void aDecisionThatStillWaitsInTheOutboxIsNotTouched() {
        resolve(id, "APPROVE", "Checked");

        cases.open(event);

        assertThat(isUnsent()).isTrue();
        assertThat(entries()).doesNotContain(RESENT);
    }

    @Test
    void tenRepeatsAtOnceSendTheDecisionAgainOnce() throws Exception {
        decideAndSend("2 hours");
        Callable<Boolean> repeat = () -> {
            cases.open(event);
            return true;
        };

        together(Collections.nCopies(10, repeat));

        assertThat(entries()).containsOnlyOnce(RESENT).filteredOn(REPLAYED::equals).hasSize(10);
    }

    @Test
    void anotherLossAnHourLaterIsRepairedToo() {
        decideAndSend("2 hours");
        cases.open(event);
        sent("5 minutes");
        cases.open(event);
        assertThat(isUnsent()).isFalse();

        sent("2 hours");
        cases.open(event);

        assertThat(isUnsent()).isTrue();
        assertThat(entries()).filteredOn(RESENT::equals).hasSize(2);
    }

    @Test
    void nothingIsSentAgainThatCannotBeRecorded() {
        decideAndSend("2 hours");

        whileTheAuditLogAcceptsOnly("outcome <> 'RESENT'", () ->
                assertThatThrownBy(() -> cases.open(event)).hasStackTraceContaining("broken"));

        assertThat(isUnsent()).isFalse();
        assertThat(entries()).doesNotContain(REPLAYED, RESENT);
    }

    private void decideAndSend(String ago) {
        assertThat(resolve(id, "APPROVE", "Checked").statusCode()).isEqualTo(200);
        sent(ago);
    }

    private void sent(String ago) {
        db.sql("UPDATE outbox SET sent_at = now() - ?::interval WHERE message_key = ?").params(ago, senderOf(id)).update();
    }

    private boolean isUnsent() {
        return db.sql("SELECT sent_at IS NULL FROM outbox WHERE message_key = ?").param(senderOf(id))
                .query(Boolean.class).single();
    }

    private List<String> entries() {
        return db.sql("""
                SELECT actor || ' ' || action || ' ' || entity_type || ' ' || outcome FROM audit_log
                WHERE entity_id = ? AND correlation_id = ? ORDER BY id""").params(id, correlation)
                .query(String.class).list();
    }
}
