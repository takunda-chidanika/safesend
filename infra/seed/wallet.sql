-- Two invented customers. Existing accounts are left alone, so it is safe to run twice.
INSERT INTO accounts (id, owner_id, account_number, opening_balance, balance) VALUES
    ('11111111-1111-4111-8111-111111111111', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '1000000001', 10000.00, 10000.00),
    ('22222222-2222-4222-8222-222222222222', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '1000000002', 10000.00, 10000.00)
ON CONFLICT DO NOTHING;
