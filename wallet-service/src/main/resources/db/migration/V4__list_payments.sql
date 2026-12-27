-- For the newest payments of one account. Sent ones are ordered by their request, received ones by their arrival.
-- The ledger comes first, because a settlement writes it before the transfer. The other order could deadlock with one.
CREATE INDEX ledger_entries_received ON ledger_entries (account_id, created_at, transfer_id) WHERE direction = 'CREDIT';
CREATE INDEX transfers_sent ON transfers (sender_account_id, created_at, id);
