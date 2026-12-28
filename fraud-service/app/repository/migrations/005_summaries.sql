-- The summaries of held payments, and their audit entries. No existing row changes.
-- "decisions" is locked first (by REFERENCES), as in scoring. In the other order, this and a payment could each wait
-- for the other.

CREATE TABLE summaries (
    -- One summary per payment. The service relies on this key when two requests arrive at the same moment.
    transfer_id   uuid PRIMARY KEY REFERENCES decisions,
    written_by    varchar(5) NOT NULL CHECK (written_by IN ('AI', 'RULES')),
    what_happened varchar(600) NOT NULL CHECK (what_happened <> ''),
    -- A list of [code, explanation].
    reasons       jsonb NOT NULL CHECK (jsonb_array_length(reasons) BETWEEN 1 AND 10),
    what_to_check varchar(200)[] NOT NULL CHECK (cardinality(what_to_check) BETWEEN 1 AND 3),
    -- The daily job deletes a row by this time.
    created_at    timestamptz NOT NULL
);

-- A summary is written and deleted, but never changed. The service owns the table, so this stops mistakes and not an
-- attacker, like the triggers of audit_log.
REVOKE ALL ON summaries FROM CURRENT_USER;
GRANT SELECT, INSERT, DELETE ON summaries TO CURRENT_USER;

-- WRITE_SUMMARY is either WRITTEN or REFUSED. All other actions keep their rules of 004.
ALTER TABLE audit_log
    DROP CONSTRAINT known_outcome,
    ADD CONSTRAINT known_outcome CHECK (
        outcome IN ('APPROVE', 'REVIEW', 'BLOCK', 'REPUBLISHED', 'REFUSED', 'WRITTEN')),
    DROP CONSTRAINT reasons_fit_the_outcome,
    ADD CONSTRAINT reasons_fit_the_outcome CHECK (
        CASE
            WHEN outcome = 'APPROVE' THEN true
            WHEN outcome IN ('REPUBLISHED', 'WRITTEN') THEN reason_code IS NULL
            ELSE reason_code IS NOT NULL
        END),
    DROP CONSTRAINT only_readings_are_refused,
    ADD CONSTRAINT the_outcome_fits_the_action CHECK (
        CASE action
            WHEN 'READ_EVENT' THEN outcome = 'REFUSED' AND event_position IS NOT NULL
            WHEN 'READ_COMPARISON' THEN outcome = 'REFUSED' AND event_position IS NULL
            WHEN 'WRITE_SUMMARY' THEN outcome IN ('WRITTEN', 'REFUSED') AND event_position IS NULL
            ELSE outcome NOT IN ('REFUSED', 'WRITTEN') AND event_position IS NULL
        END);
