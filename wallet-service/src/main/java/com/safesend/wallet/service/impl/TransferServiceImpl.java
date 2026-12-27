package com.safesend.wallet.service.impl;

import com.safesend.wallet.domain.Account;
import com.safesend.wallet.domain.AuditEntry;
import com.safesend.wallet.domain.ListedTransfer;
import com.safesend.wallet.domain.Transfer;
import com.safesend.wallet.domain.TransferRefused;
import com.safesend.wallet.dto.TransferListResponse;
import com.safesend.wallet.dto.TransferRequest;
import com.safesend.wallet.dto.TransferResponse;
import com.safesend.wallet.enums.AuditOutcome;
import com.safesend.wallet.enums.RefusalReason;
import com.safesend.wallet.repository.AccountRepository;
import com.safesend.wallet.repository.AuditLogRepository;
import com.safesend.wallet.repository.ListedTransferRepository;
import com.safesend.wallet.repository.OutboxRepository;
import com.safesend.wallet.repository.TransferRepository;
import com.safesend.wallet.service.TransferService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
class TransferServiceImpl implements TransferService {

    private static final String REQUEST = "REQUEST_TRANSFER";
    private static final String READ = "READ_TRANSFER";
    private static final int LIST_SIZE = 20;
    private static final Logger log = LoggerFactory.getLogger(TransferServiceImpl.class);

    private record Result(Transfer transfer, AuditOutcome outcome) { }

    private final TransactionOperations transaction;
    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final ListedTransferRepository listedTransfers;
    private final OutboxRepository outbox;
    private final AuditLogRepository auditLog;

    TransferServiceImpl(TransactionOperations transaction, AccountRepository accounts, TransferRepository transfers,
            ListedTransferRepository listedTransfers, OutboxRepository outbox, AuditLogRepository auditLog) {
        this.transaction = transaction;
        this.accounts = accounts;
        this.transfers = transfers;
        this.listedTransfers = listedTransfers;
        this.outbox = outbox;
        this.auditLog = auditLog;
    }

    @Override
    public Optional<TransferResponse> find(UUID userId, UUID id) {
        Optional<Transfer> own = transfers.findSentBy(userId, id);
        if (own.isEmpty() && transfers.exists(id)) {
            auditLog.add(AuditEntry.refused(userId, READ, "TRANSFER", id, RefusalReason.NOT_OWNER, UUID.randomUUID()));
        }
        return own.map(transfer -> TransferResponse.of(transfer,
                accounts.find(transfer.recipientAccountId()).orElseThrow().number()));
    }

    /** Reads one more than it shows, which answers whether there are more without counting them all. */
    @Override
    public TransferListResponse listNewest(UUID userId) {
        List<ListedTransfer> newest = listedTransfers.findNewest(userId, LIST_SIZE + 1);
        return TransferListResponse.of(newest.stream().limit(LIST_SIZE).toList(), newest.size() > LIST_SIZE);
    }

    /** Not @Transactional: a refusal is recorded after the rollback, so that its audit entry survives. */
    @Override
    public TransferResponse request(UUID userId, TransferRequest request, String idempotencyKey) {
        UUID correlationId = UUID.randomUUID();
        try {
            Result result = transaction.execute(status -> acceptOrReplay(userId, request, idempotencyKey, correlationId));
            // Only now is it committed. Logged earlier, a failed commit would leave a line for a missing payment.
            log.info("Transfer {} {}, correlation {}", result.transfer().id(), result.outcome(), correlationId);
            return TransferResponse.of(result.transfer(), request.recipientNumber());
        } catch (TransferRefused refused) {
            recordRefusal(userId, request.senderAccountId(), refused, correlationId);
            throw refused;
        }
    }

    private Result acceptOrReplay(UUID userId, TransferRequest request, String idempotencyKey, UUID correlationId) {
        // The lock comes first. It makes payments from one account take turns, also two copies of one request.
        // Checking the owner in the same step keeps strangers away from the row and from everything below.
        Account sender = accounts.lockOwned(request.senderAccountId(), userId)
                .orElseThrow(() -> new TransferRefused(accounts.exists(request.senderAccountId())
                        ? RefusalReason.NOT_OWNER : RefusalReason.SENDER_NOT_FOUND));
        Optional<UUID> recipientId = accounts.find(request.recipientNumber()).map(Account::id);
        Optional<Transfer> existing = transfers.find(sender.id(), idempotencyKey);
        if (existing.isPresent()) {
            return replay(userId, existing.get(), request, recipientId, correlationId);
        }
        // PostgreSQL keeps microseconds. Dropping the rest makes a replay answer exactly the same.
        Transfer transfer = Transfer.request(sender.id(),
                recipientId.orElseThrow(() -> new TransferRefused(RefusalReason.RECIPIENT_NOT_FOUND)),
                request.money(), idempotencyKey, Instant.now().truncatedTo(ChronoUnit.MICROS));
        return accept(userId, sender, transfer, correlationId);
    }

    private Result accept(UUID userId, Account sender, Transfer transfer, UUID correlationId) {
        accounts.save(sender.reserve(transfer.amount()));
        transfers.add(transfer);
        outbox.addTransferRequested(transfer, correlationId);
        return record(userId, transfer, AuditOutcome.ACCEPTED, correlationId);
    }

    private Result replay(UUID userId, Transfer existing, TransferRequest request, Optional<UUID> recipientId,
            UUID correlationId) {
        boolean sameDetails = existing.amount().equals(request.money())
                && recipientId.equals(Optional.of(existing.recipientAccountId()));
        if (!sameDetails) {
            throw new TransferRefused(RefusalReason.IDEMPOTENCY_KEY_REUSED);
        }
        return record(userId, existing, AuditOutcome.REPLAYED, correlationId);
    }

    private Result record(UUID userId, Transfer transfer, AuditOutcome outcome, UUID correlationId) {
        auditLog.add(new AuditEntry(Instant.now(), userId.toString(), REQUEST, "TRANSFER", transfer.id(), outcome,
                Optional.empty(), correlationId));
        return new Result(transfer, outcome);
    }

    /**
     * If the entry cannot be saved, the caller gets an error and not the refusal: nothing changed, a retry is safe,
     * and no refusal goes missing from the audit log unnoticed.
     */
    private void recordRefusal(UUID userId, UUID senderAccountId, TransferRefused refused, UUID correlationId) {
        log.info("Transfer from account {} REFUSED, {}, correlation {}", senderAccountId, refused.reason(), correlationId);
        auditLog.add(AuditEntry.refused(userId, REQUEST, "ACCOUNT", senderAccountId, refused.reason(), correlationId));
    }
}
