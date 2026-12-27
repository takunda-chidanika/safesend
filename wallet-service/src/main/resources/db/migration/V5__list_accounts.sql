-- Not in V4: a new payment writes transfers before accounts and a settlement the reverse, so holding both could deadlock.
CREATE INDEX accounts_of_owner ON accounts (owner_id, account_number);
