-- The audit log also records what became of each fraud decision.
ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'ACCEPTED', 'REPLAYED', 'REFUSED', 'COMPLETED', 'REJECTED', 'IN_REVIEW', 'IGNORED'));
