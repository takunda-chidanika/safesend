-- The events that the wallet, this service and fraud could not use. Key and value are the exact bytes, because the same
-- bytes are sent again. Both can be missing, and nobody may see them. A job deletes a row 29 days after set_aside_at.
CREATE TABLE set_aside_events (
    id                 uuid PRIMARY KEY,
    service            varchar(10) NOT NULL CHECK (service IN ('WALLET', 'CASES', 'FRAUD')),
    original_topic     varchar(100) NOT NULL,
    original_partition integer NOT NULL,
    original_offset    bigint NOT NULL,
    reason             varchar(50) NOT NULL CHECK (reason IN (
        'UNREADABLE_EVENT', 'UNKNOWN_TRANSFER', 'DETAILS_DO_NOT_MATCH', 'EVENT_ID_REUSED')),
    set_aside_at       timestamptz NOT NULL,
    -- From the event, or calculated from the position. The same as in the audit entry of the service that refused it.
    correlation_id     uuid NOT NULL,
    message_key        bytea,
    value              bytea,
    -- When an analyst asked to send it again, and when Kafka confirmed that.
    requested_at       timestamptz,
    sent_at            timestamptz,
    CONSTRAINT sent_only_after_a_request CHECK (sent_at IS NULL OR requested_at IS NOT NULL)
);

-- A second copy of the same event is not saved. Hashes, because an index cannot hold large values.
CREATE UNIQUE INDEX same_event_once ON set_aside_events
    (service, original_topic, original_partition, original_offset, sha256(message_key), sha256(value))
    NULLS NOT DISTINCT;

ALTER TABLE audit_log
    DROP CONSTRAINT audit_log_outcome_check,
    ADD CONSTRAINT audit_log_outcome_check CHECK (outcome IN (
        'OPENED', 'REPLAYED', 'ALLOWED', 'APPROVED', 'REJECTED', 'ADDED', 'RESENT', 'REQUESTED', 'REFUSED'));
