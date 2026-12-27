-- Money is numeric(15,2): 13 digits before the point, as in contracts/.

CREATE TABLE cases (
    id                   uuid PRIMARY KEY,
    transfer_id          uuid NOT NULL,
    sender_account_id    uuid NOT NULL,
    recipient_account_id uuid NOT NULL,
    amount               numeric(15, 2) NOT NULL CHECK (amount > 0),
    currency             varchar(3) NOT NULL CHECK (currency = 'ZAR'),
    -- Empty for the old rule, which has no score.
    score                integer CHECK (score >= 0),
    reasons              varchar(50)[] NOT NULL CHECK (cardinality(reasons) > 0),
    decided_by           varchar(3) NOT NULL CHECK (decided_by IN ('OLD', 'NEW')),
    correlation_id       uuid NOT NULL,
    status               varchar(20) NOT NULL CONSTRAINT known_status CHECK (status IN ('OPEN')),
    -- When fraud sent the payment to a person. opened_at is later if this service was behind.
    held_since           timestamptz NOT NULL,
    opened_at            timestamptz NOT NULL,
    CONSTRAINT one_case_per_transfer UNIQUE (transfer_id),
    CONSTRAINT different_accounts CHECK (sender_account_id <> recipient_account_id)
);
CREATE INDEX cases_longest_held_first ON cases (status, held_since, id);

CREATE TABLE processed_events (
    event_id     uuid PRIMARY KEY,
    -- Tells a true repeat from an event ID that was used for another transfer.
    transfer_id  uuid NOT NULL,
    processed_at timestamptz NOT NULL
);

CREATE TABLE audit_log (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    timestamptz NOT NULL,
    actor          varchar(100) NOT NULL,
    action         varchar(50) NOT NULL,
    entity_type    varchar(50) NOT NULL,
    entity_id      uuid NOT NULL,
    outcome        varchar(20) NOT NULL CHECK (outcome IN ('OPENED', 'REPLAYED', 'ALLOWED', 'REFUSED')),
    reason_code    varchar(50),
    correlation_id uuid NOT NULL,
    CONSTRAINT refusals_have_a_reason CHECK ((outcome = 'REFUSED') = (reason_code IS NOT NULL))
);

CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is insert-only, so % is refused', TG_TABLE_NAME, TG_OP;
END $$;

CREATE TRIGGER audit_log_insert_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
