-- Money is numeric(15,2): 13 digits before the point, as in contracts/.

CREATE TABLE accounts (
    id              uuid PRIMARY KEY,
    owner_id        uuid NOT NULL,
    account_number  varchar(10) NOT NULL UNIQUE CHECK (account_number ~ '^[0-9]{10}$'),
    -- Kept so that balance = opening balance + credits - debits can be proved from the ledger.
    opening_balance numeric(15, 2) NOT NULL CHECK (opening_balance >= 0),
    balance         numeric(15, 2) NOT NULL,
    reserved        numeric(15, 2) NOT NULL DEFAULT 0,
    CONSTRAINT reserved_within_balance CHECK (reserved >= 0 AND reserved <= balance)
);

CREATE TABLE transfers (
    id                   uuid PRIMARY KEY,
    sender_account_id    uuid NOT NULL REFERENCES accounts,
    recipient_account_id uuid NOT NULL REFERENCES accounts,
    amount               numeric(15, 2) NOT NULL CHECK (amount > 0),
    status               varchar(20) NOT NULL CHECK (status IN ('PENDING', 'IN_REVIEW', 'COMPLETED', 'REJECTED')),
    idempotency_key      varchar(64) NOT NULL,
    created_at           timestamptz NOT NULL,
    CONSTRAINT different_accounts CHECK (sender_account_id <> recipient_account_id),
    CONSTRAINT one_transfer_per_key UNIQUE (sender_account_id, idempotency_key)
);

CREATE TABLE ledger_entries (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id uuid NOT NULL REFERENCES transfers,
    account_id  uuid NOT NULL REFERENCES accounts,
    direction   varchar(6) NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount      numeric(15, 2) NOT NULL CHECK (amount > 0),
    created_at  timestamptz NOT NULL,
    CONSTRAINT one_debit_and_one_credit UNIQUE (transfer_id, direction)
);

CREATE TABLE outbox (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id    uuid NOT NULL UNIQUE,
    topic       varchar(100) NOT NULL,
    message_key varchar(100) NOT NULL,
    -- Text, not jsonb, so that a repeat is sent exactly as it was first written.
    payload     text NOT NULL,
    created_at  timestamptz NOT NULL,
    sent_at     timestamptz
);
CREATE INDEX outbox_unsent ON outbox (id) WHERE sent_at IS NULL;

CREATE TABLE processed_events (
    event_id     uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL
);

CREATE TABLE audit_log (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    timestamptz NOT NULL,
    actor          varchar(100) NOT NULL,
    action         varchar(50) NOT NULL,
    entity_type    varchar(50) NOT NULL,
    entity_id      uuid NOT NULL,
    outcome        varchar(20) NOT NULL CHECK (outcome IN ('ACCEPTED', 'REPLAYED', 'REFUSED')),
    reason_code    varchar(50),
    correlation_id uuid NOT NULL,
    CONSTRAINT refusals_have_a_reason CHECK ((outcome = 'REFUSED') = (reason_code IS NOT NULL))
);

CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is insert-only, so % is refused', TG_TABLE_NAME, TG_OP;
END $$;

CREATE TRIGGER ledger_entries_insert_only BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER audit_log_insert_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
