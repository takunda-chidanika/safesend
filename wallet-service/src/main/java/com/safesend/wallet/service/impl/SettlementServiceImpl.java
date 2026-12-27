package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AuditEntry;
import com.safesend.wallet.domain.LedgerEntry;
import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.domain.TransferDecision;
import com.safesend.wallet.domain.WrongEvent;
import com.safesend.wallet.enums.AuditOutcome;
import com.safesend.wallet.enums.WrongEventReason;
import com.safesend.wallet.repository.AccountRepository;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.repository.LedgerRepository;
import com.safesend.wallet.repository.ProcessedEventRepository;
import com.safesend.wallet.repository.TransferRepository;
import com.safesend.wallet.service.SettlementService;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Exceptions name no IDs or amounts, because they end up in the technical log. */
@Service
class SettlementServiceImpl implements SettlementService {

    private static final Logger log = LoggerFactory.getLogger(SettlementServiceImpl.class);

    private final TransactionOperations transaction;
    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final LedgerRepository ledger;
    private final ProcessedEventRepository processedEvents;
    private final AuditLogRepository auditLog;

    SettlementServiceImpl(TransactionOperations transaction, AccountRepository accounts, TransferRepository transfers,
            LedgerRepository ledger, ProcessedEventRepository processedEvents, AuditLogRepository auditLog) {
        this.transaction = transaction;
        this.accounts = accounts;
        this.transfers = transfers;
        this.ledger = ledger;
        this.processedEvents = processedEvents;
        this.auditLog = auditLog;
    }

    @Override
    public void settle(TransferDecision decision) {
        AuditOutcome outcome = transaction.execute(status -> applyOnce(decision));
        // Only now is it committed. Logged earlier, a failed commit would leave a line for money that never moved.
        log.info("Transfer {} {}, correlation {}", decision.transferId(), outcome, decision.correlationId());
    }

    private AuditOutcome applyOnce(TransferDecision decision) {
        // The locks come first. A transfer read before them could have been settled while this waited.
        Map<UUID, Account> locked = lockInIdOrder(decision.senderAccountId(), decision.recipientAccountId());
        Transfer transfer = transfers.find(decision.transferId())
                .orElseThrow(() -> unknown("The decision is for an unknown transfer"));
        if (!decision.matches(transfer)) {
            throw new WrongEvent(WrongEventReason.DETAILS_DO_NOT_MATCH, "The decision does not match its transfer");
        }
        AuditOutcome outcome;
        if (!processedEvents.addIfNew(decision.eventId())) {
            // The first time, this event would have ended the state it now finds, so the ID belongs to another decision.
            // Skipping this one would leave its money reserved forever.
            if (decision.canChange(transfer)) {
                throw new WrongEvent(WrongEventReason.EVENT_ID_REUSED,
                        "The event ID was already used for another decision");
            }
            outcome = AuditOutcome.REPLAYED;
        } else if (!decision.canChange(transfer)) {
            outcome = AuditOutcome.IGNORED;
        } else {
            outcome = apply(decision, transfer, locked);
        }
        auditLog.add(new AuditEntry(Instant.now(), decision.actor(), decision.action(), "TRANSFER", transfer.id(),
                outcome, Optional.empty(), decision.correlationId()));
        return outcome;
    }

    /** The same order for everyone. Otherwise two customers paying each other could each wait for the other's lock. */
    private Map<UUID, Account> lockInIdOrder(UUID sender, UUID recipient) {
        var locked = new TreeMap<UUID, Account>();
        locked.put(sender, null);
        locked.put(recipient, null);
        locked.replaceAll((id, none) -> accounts.lock(id)
                .orElseThrow(() -> unknown("The decision names an unknown account")));
        return locked;
    }

    /**
     * Final, and not just early: the wallet tells the others about a transfer only after it is committed. The exception
     * is a database restored from an older backup, which has lost its newest transfers. Trying again would not bring
     * them back either. Their decisions are kept for 30 days, and can be run again once the transfers are repaired.
     */
    private static WrongEvent unknown(String message) {
        return new WrongEvent(WrongEventReason.UNKNOWN_TRANSFER, message);
    }

    private AuditOutcome apply(TransferDecision decision, Transfer transfer, Map<UUID, Account> locked) {
        Transfer decided = decision.applyTo(transfer);
        transfers.saveStatus(decided);
        Account sender = locked.get(transfer.senderAccountId());
        return switch (decided.status()) {
            case COMPLETED -> {
                accounts.save(sender.pay(transfer.amount()));
                accounts.save(locked.get(transfer.recipientAccountId()).receive(transfer.amount()));
                LedgerEntry.bothSidesOf(transfer, Instant.now()).forEach(ledger::add);
                yield AuditOutcome.COMPLETED;
            }
            case REJECTED -> {
                accounts.save(sender.release(transfer.amount()));
                yield AuditOutcome.REJECTED;
            }
            case IN_REVIEW -> AuditOutcome.IN_REVIEW;
            case PENDING -> throw new IllegalStateException("A decision left the transfer undecided");
        };
    }
}
