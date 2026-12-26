-- Money is numeric(15,2): 13 digits before the point, as in contracts/.

CREATE TABLE decisions (
    -- One decision per transfer. The service relies on this key.
    transfer_id    uuid PRIMARY KEY,
    old_decision   varchar(10) NOT NULL CHECK (old_decision IN ('APPROVE', 'REVIEW')),
    final_decision varchar(10) NOT NULL CHECK (final_decision IN ('APPROVE', 'REVIEW')),
    decided_by     varchar(3) NOT NULL CHECK (decided_by = 'OLD'),
    mode           varchar(10) NOT NULL CHECK (mode = 'LEGACY'),
    -- Text, not jsonb, so that a repeat is published exactly as it was first written.
    event          text NOT NULL,
    decided_at     timestamptz NOT NULL,
    CONSTRAINT the_old_rule_decides CHECK (final_decision = old_decision)
);

CREATE TABLE transfer_history (
    transfer_id          uuid PRIMARY KEY REFERENCES decisions,
    sender_account_id    uuid NOT NULL,
    recipient_account_id uuid NOT NULL,
    amount               numeric(15, 2) NOT NULL CHECK (amount > 0),
    requested_at         timestamptz NOT NULL,
    CONSTRAINT different_accounts CHECK (sender_account_id <> recipient_account_id)
);

CREATE TABLE audit_log (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    timestamptz NOT NULL,
    actor          varchar(100) NOT NULL,
    action         varchar(50) NOT NULL,
    entity_type    varchar(50) NOT NULL,
    entity_id      uuid NOT NULL,
    outcome        varchar(20) NOT NULL CHECK (outcome IN ('APPROVE', 'REVIEW', 'REPUBLISHED')),
    reason_code    varchar(50),
    correlation_id uuid NOT NULL,
    CONSTRAINT reviews_have_a_reason CHECK ((outcome = 'REVIEW') = (reason_code IS NOT NULL))
);

CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is insert-only, so % is refused', TG_TABLE_NAME, TG_OP;
END $$;

CREATE TRIGGER audit_log_insert_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
