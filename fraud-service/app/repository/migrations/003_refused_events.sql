-- Bad events are recorded once and set aside, see ADR 0010. The rules of 002 stay the same for every other entry.

ALTER TABLE audit_log
    -- <topic>/<partition>/<offset>. Unique, so an event gets one entry, also after a restart or with two services.
    -- PostgreSQL does not compare NULLs, so all other entries can leave it empty.
    ADD COLUMN event_position varchar(300) CONSTRAINT one_entry_per_event UNIQUE,
    DROP CONSTRAINT known_outcome,
    ADD CONSTRAINT known_outcome CHECK (outcome IN ('APPROVE', 'REVIEW', 'BLOCK', 'REPUBLISHED', 'REFUSED')),
    -- Only reading an event is refused, and only such an entry has a position. reasons_fit_the_outcome of 002 already
    -- asks for a reason.
    ADD CONSTRAINT only_events_are_refused CHECK (
        (outcome = 'REFUSED') = (action = 'READ_EVENT') AND (outcome = 'REFUSED') = (event_position IS NOT NULL));
