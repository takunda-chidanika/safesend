-- Few payments wait at any time, so looking for them stays fast however many are finished.
-- Not in V6: a settlement writes audit_log before transfers, so holding both could deadlock with it.
CREATE INDEX transfers_unfinished ON transfers (id) WHERE status IN ('PENDING', 'IN_REVIEW');
