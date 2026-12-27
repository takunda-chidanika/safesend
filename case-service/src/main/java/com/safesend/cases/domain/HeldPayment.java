package com.safesend.cases.domain;

import com.safesend.cases.enums.DecidedBy;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A payment that waits for a person, and why. The score is empty for the old rule. It is not compared with the
 * decision, because the limits are fraud's own rule. The exceptions name no values, because they end up in the log.
 */
public record HeldPayment(UUID transferId, UUID senderAccountId, UUID recipientAccountId, Money amount,
        Optional<Integer> score, List<String> reasons, DecidedBy decidedBy) {

    /** Only the shape, so that a new fraud rule needs no change here. */
    private static final Pattern REASON_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,49}");

    public HeldPayment {
        if (senderAccountId.equals(recipientAccountId)) {
            throw new IllegalArgumentException("Sender and recipient are the same account");
        }
        if (score.isPresent() && score.get() < 0) {
            throw new IllegalArgumentException("A score is never negative");
        }
        if (reasons.isEmpty() || !reasons.stream().allMatch(code -> REASON_CODE.matcher(code).matches())) {
            throw new IllegalArgumentException("A held payment needs reasons, each of them a code");
        }
        reasons = List.copyOf(reasons);
    }

    /** The order of the reasons means nothing. */
    public boolean hasSameDetailsAs(HeldPayment other) {
        return transferId.equals(other.transferId)
                && senderAccountId.equals(other.senderAccountId)
                && recipientAccountId.equals(other.recipientAccountId)
                && amount.equals(other.amount)
                && score.equals(other.score)
                && Set.copyOf(reasons).equals(Set.copyOf(other.reasons))
                && decidedBy == other.decidedBy;
    }
}
