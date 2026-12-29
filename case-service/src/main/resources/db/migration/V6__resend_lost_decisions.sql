-- Finds the event of a case, to send it again if it was lost. PostgreSQL calculates the column itself, for old rows now
-- and for each new one. So it is also right for an event that an older version of the service saves later.
ALTER TABLE outbox ADD COLUMN case_id uuid
    GENERATED ALWAYS AS (((payload::jsonb) #>> '{data,caseId}')::uuid) STORED;
CREATE INDEX outbox_event_of_case ON outbox (case_id);

ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'OPENED', 'REPLAYED', 'ALLOWED', 'APPROVED', 'REJECTED', 'ADDED', 'RESENT', 'REFUSED'));
