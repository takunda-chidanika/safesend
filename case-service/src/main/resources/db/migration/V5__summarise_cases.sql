-- What fraud says about a held payment, in words. In its own table, because a decided case can never change, but a
-- summary is deleted within 30 days. The limits are those of the answer that fraud and this service agreed on.
CREATE TABLE case_summaries (
    -- One for each case. Nothing keeps a summary whose case is gone.
    case_id       uuid PRIMARY KEY REFERENCES cases ON DELETE CASCADE,
    written_by    varchar(5) NOT NULL CHECK (written_by IN ('RULES', 'AI')),
    what_happened varchar(600) NOT NULL CHECK (what_happened <> ''),
    -- The code and the explanation of one reason are at the same place in both lists.
    reason_codes  varchar(50)[] NOT NULL CHECK (cardinality(reason_codes) BETWEEN 1 AND 10),
    explanations  varchar(300)[] NOT NULL,
    what_to_check varchar(200)[] NOT NULL CHECK (cardinality(what_to_check) BETWEEN 1 AND 3),
    -- When fraud wrote it. How long it is kept depends on cases.opened_at.
    created_at    timestamptz NOT NULL,
    CONSTRAINT every_reason_is_explained CHECK (cardinality(reason_codes) = cardinality(explanations))
);

-- Only added and deleted, never changed.
CREATE TRIGGER summaries_are_final BEFORE UPDATE ON case_summaries
    FOR EACH ROW EXECUTE FUNCTION refuse_change();

ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'OPENED', 'REPLAYED', 'ALLOWED', 'APPROVED', 'REJECTED', 'ADDED', 'REFUSED'));
