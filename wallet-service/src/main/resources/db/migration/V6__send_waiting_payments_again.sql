-- For payments that wait too long. Their first event is sent again, so its row must be found by the payment.
-- Read from the event by PostgreSQL itself, also for old rows and for those that an older wallet still adds.
ALTER TABLE outbox
    ADD COLUMN transfer_id uuid GENERATED ALWAYS AS ((payload::jsonb #>> '{data,transferId}')::uuid) STORED,
    ADD COLUMN resends integer NOT NULL DEFAULT 0;
CREATE INDEX outbox_of_transfer ON outbox (transfer_id);

ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'ACCEPTED', 'REPLAYED', 'REFUSED', 'COMPLETED', 'REJECTED', 'IN_REVIEW', 'IGNORED', 'RESENT'));
