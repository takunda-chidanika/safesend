-- For the lists of one customer: the accounts, and the newest payments of each account in both directions.
CREATE INDEX accounts_of_owner ON accounts (owner_id, account_number);
CREATE INDEX transfers_sent ON transfers (sender_account_id, created_at, id);
-- Only completed payments, because a recipient sees no others.
CREATE INDEX transfers_received ON transfers (recipient_account_id, created_at, id) WHERE status = 'COMPLETED';
