-- For the comparison of the old and the new rules. No row changes.
-- Both steps make payments wait until this file is done, and both read a whole table once. The runner uses one
-- transaction per file, so CREATE INDEX CONCURRENTLY is not possible.
-- "decisions" comes first, as in scoring. In the other order, this and a payment could each wait for the other.

-- Only the payments that differ, so the index stays small and most payments do not touch it.
CREATE INDEX decisions_that_differ ON decisions (decided_at DESC, transfer_id DESC)
    WHERE old_decision <> new_decision;

-- READ_EVENT keeps exactly its rules of 003. A refused comparison is not an event, so it has no position.
-- reasons_fit_the_outcome of 002 already asks both for a reason.
ALTER TABLE audit_log
    DROP CONSTRAINT only_events_are_refused,
    ADD CONSTRAINT only_readings_are_refused CHECK (
        CASE action
            WHEN 'READ_EVENT' THEN outcome = 'REFUSED' AND event_position IS NOT NULL
            WHEN 'READ_COMPARISON' THEN outcome = 'REFUSED' AND event_position IS NULL
            ELSE outcome <> 'REFUSED' AND event_position IS NULL
        END);
