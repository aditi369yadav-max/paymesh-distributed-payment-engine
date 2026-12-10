INSERT INTO payment_providers (code, display_name, weight, min_amount_minor, max_amount_minor) VALUES
    ('ALPHA', 'Bank Alpha', 50, 100, 10000000),
    ('BETA',  'Bank Beta',  30, 100, 20000000),
    ('GAMMA', 'Bank Gamma', 20, 100,  5000000);

-- The one platform asset account; funding a wallet debits it.
INSERT INTO accounts (public_id, owner_user_id, type, currency, normal_side, allow_negative)
VALUES ('00000000-0000-0000-0000-000000000001', NULL, 'SYSTEM_CASH', 'INR', 'DEBIT', FALSE);
INSERT INTO account_balances (account_id, allow_negative)
SELECT id, allow_negative FROM accounts WHERE public_id = '00000000-0000-0000-0000-000000000001';
