-- For infra/demo/rules.sh, in wallet_db: four accounts of customer 1, one for each case, and two more of customer 2 to
-- pay into. Existing accounts are left alone, so it is safe to run twice.
INSERT INTO accounts (id, owner_id, account_number, opening_balance, balance) VALUES
    ('33333333-3333-4333-8333-333333333333', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '1000000003', 15000.00, 15000.00),
    ('44444444-4444-4444-8444-444444444444', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '1000000004', 15000.00, 15000.00),
    ('55555555-5555-4555-8555-555555555555', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '1000000005', 15000.00, 15000.00),
    ('66666666-6666-4666-8666-666666666666', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '1000000006', 15000.00, 15000.00),
    ('77777777-7777-4777-8777-777777777777', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '1000000007', 0.00, 0.00),
    ('88888888-8888-4888-8888-888888888888', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '1000000008', 0.00, 0.00)
ON CONFLICT DO NOTHING;
