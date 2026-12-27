-- For infra/demo/rules.sh, in fraud_db: 20 earlier payments for each of the four accounts of rules-wallet.sql, 2 to 21
-- days old, so that the new rules know what is usual. All went to customer 1's first account, which the demo never pays.
-- They are invented and exist only here: the wallet never moved this money. The mode LEGACY says that only the old
-- rule judged them, so the comparison does not count them as compared.
--
-- One statement, so the payments and their audit entries are saved together or not at all. The IDs are always the
-- same and existing payments are left alone, so it is safe to run twice.
WITH earlier AS MATERIALIZED (
    SELECT md5('rules demo ' || sender || ' ' || day)::uuid AS transfer_id, sender, amount,
           '11111111-1111-4111-8111-111111111111'::uuid AS recipient,
           date_trunc('milliseconds', now()) - (day + 1) * interval '1 day' AS paid_at,
           gen_random_uuid() AS correlation_id
    FROM (VALUES
        ('33333333-3333-4333-8333-333333333333'::uuid, 200.00::numeric(15, 2)),
        ('44444444-4444-4444-8444-444444444444', 200.00),
        ('55555555-5555-4555-8555-555555555555', 200.00),
        ('66666666-6666-4666-8666-666666666666', 2000.00)) AS senders (sender, amount),
        generate_series(1, 20) AS day
), decided AS (
    INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at)
    -- The same form as contracts/transfer.scored.v1.schema.json, but it is never published.
    SELECT transfer_id, 'APPROVE', 'APPROVE', 'OLD', 'LEGACY', json_build_object(
        'eventId', gen_random_uuid(), 'type', 'transfer.scored', 'version', 1,
        'occurredAt', to_char(paid_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'),
        'correlationId', correlation_id,
        'data', json_build_object(
            'transferId', transfer_id, 'senderAccountId', sender, 'recipientAccountId', recipient,
            'amount', amount::text, 'currency', 'USD', 'score', NULL, 'decision', 'APPROVE', 'decidedBy', 'OLD',
            'reasons', json_build_array()))::text, paid_at
    FROM earlier
    ON CONFLICT DO NOTHING RETURNING transfer_id
), history AS (
    INSERT INTO transfer_history (transfer_id, sender_account_id, recipient_account_id, amount, requested_at)
    SELECT transfer_id, sender, recipient, amount, paid_at FROM earlier JOIN decided USING (transfer_id)
)
-- The actor and the action say that this is demo data, and the time is when it was added, not when it claims to be.
INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id)
SELECT now(), 'demo-data', 'ADD_DEMO_PAYMENT', 'TRANSFER', transfer_id, 'APPROVE', 'DEMO_DATA', correlation_id
FROM earlier JOIN decided USING (transfer_id);
