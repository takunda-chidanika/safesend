-- Where Kafka keeps an event that was refused, such as transfer.scored/3/17. Empty for every other entry.
-- Unique, so an event has one entry, also after a restart or when two copies of the service refuse it at the same moment.
ALTER TABLE audit_log ADD COLUMN event_position varchar(300) CONSTRAINT one_refusal_per_event UNIQUE;
