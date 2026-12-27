-- An analyst decides about a case. Cases that are open stay valid as they are.

ALTER TABLE cases
    ADD COLUMN resolved_at timestamptz,
    ADD COLUMN resolved_by uuid,
    DROP CONSTRAINT known_status,
    ADD CONSTRAINT known_status CHECK (status IN ('OPEN', 'APPROVED', 'REJECTED')),
    ADD CONSTRAINT decided_or_open CHECK (
        (status = 'OPEN') = (resolved_at IS NULL) AND (status = 'OPEN') = (resolved_by IS NULL)),
    ADD CONSTRAINT one_decision UNIQUE (id, resolved_by, resolved_at);

-- Free text about a customer, so it is in no other table. A note cannot be deleted without its case, because a decision
-- without its reason proves nothing. To remove one, delete both in one transaction.
CREATE TABLE case_notes (
    case_id    uuid PRIMARY KEY,
    author     uuid NOT NULL,
    created_at timestamptz NOT NULL,
    text       varchar(500) NOT NULL,
    -- At least one character that is not a space, a control character or otherwise invisible. CaseNote is stricter.
    CONSTRAINT note_shows_something CHECK (text ~ '[^\u0001-\u0020\u007F-\u00A0\u00AD\u034F\u061C\u115F\u1160\u1680\u17B4\u17B5\u180B-\u180F\u2000-\u200F\u2028-\u202F\u205F-\u206F\u2800\u3000\u3164\uFE00-\uFE0F\uFEFF\uFFA0]'),
    CONSTRAINT one_note UNIQUE (case_id, author, created_at),
    CONSTRAINT note_belongs_to_a_decision FOREIGN KEY (case_id, author, created_at)
        REFERENCES cases (id, resolved_by, resolved_at) DEFERRABLE INITIALLY DEFERRED
);

-- The other direction. PostgreSQL does not check it while resolved_by is empty, so an open case needs no note.
-- Both are checked at the commit, because one of the two rows has to be saved first.
ALTER TABLE cases ADD CONSTRAINT decision_has_a_note FOREIGN KEY (id, resolved_by, resolved_at)
    REFERENCES case_notes (case_id, author, created_at) DEFERRABLE INITIALLY DEFERRED;

CREATE FUNCTION refuse_new_decision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'A decision is final, so % on % is refused', TG_OP, TG_TABLE_NAME;
END $$;

CREATE TRIGGER decided_cases_are_final BEFORE UPDATE ON cases
    FOR EACH ROW WHEN (OLD.status <> 'OPEN') EXECUTE FUNCTION refuse_new_decision();
CREATE TRIGGER notes_are_final BEFORE UPDATE ON case_notes
    FOR EACH ROW EXECUTE FUNCTION refuse_new_decision();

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

ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'OPENED', 'REPLAYED', 'ALLOWED', 'APPROVED', 'REJECTED', 'REFUSED'));
