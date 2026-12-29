-- For infra/demo/failure.sh, in wallet_db: 20 invented accounts of customer 1 to pay from, and one of customer 2 to
-- pay into. Existing accounts are left alone, so it is safe to run twice.
INSERT INTO accounts (id, owner_id, account_number, opening_balance, balance)
SELECT ('f0000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'::uuid,
       (2000000000 + n)::text, 1000.00, 1000.00
FROM generate_series(1, 20) AS n
UNION ALL
SELECT 'f0000000-0000-4000-8000-000000000100'::uuid, 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'::uuid, '2000000100', 0.00, 0.00
ON CONFLICT DO NOTHING;
