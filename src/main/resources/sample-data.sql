-- Idempotent sample records; this semicolon inside a comment is safe.
INSERT INTO bank_account(account_no, owner_username, account_type, balance, status, created_at)
SELECT 900000001, 'demo', 'SAVINGS', 5000.00, 'ACTIVE', TIMESTAMP '2026-01-01 00:00:00'
WHERE EXISTS (SELECT 1 FROM app_user WHERE username='demo')
  AND NOT EXISTS (SELECT 1 FROM bank_account WHERE account_no=900000001);

INSERT INTO bank_account(account_no, owner_username, account_type, balance, status, created_at)
SELECT 900000002, 'demo', 'CURRENT', 12000.00, 'ACTIVE', TIMESTAMP '2026-01-01 00:00:00'
WHERE EXISTS (SELECT 1 FROM app_user WHERE username='demo')
  AND NOT EXISTS (SELECT 1 FROM bank_account WHERE account_no=900000002);

MERGE INTO bank_transaction (transaction_id, transaction_type, source_account, destination_account, amount, status,
                             failure_reason, details, actor_username, created_at)
KEY (transaction_id)
VALUES ('00000000-0000-4000-8000-000000000001', 'OPEN_ACCOUNT', NULL, 900000001, 5000.00, 'SUCCESS',
        NULL, 'SAVINGS sample account', 'demo', TIMESTAMP '2026-01-01 00:00:00');

MERGE INTO bank_transaction (transaction_id, transaction_type, source_account, destination_account, amount, status,
                             failure_reason, details, actor_username, created_at)
KEY (transaction_id)
VALUES ('00000000-0000-4000-8000-000000000002', 'OPEN_ACCOUNT', NULL, 900000002, 12000.00, 'SUCCESS',
        NULL, 'CURRENT sample account', 'demo', TIMESTAMP '2026-01-01 00:00:00');
