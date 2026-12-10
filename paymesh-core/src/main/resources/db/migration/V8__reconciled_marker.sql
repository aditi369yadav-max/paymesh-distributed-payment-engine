-- set the first time a successful payment is matched with the bank, so it is announced once
ALTER TABLE payment_transactions ADD COLUMN reconciled_at DATETIME(6) NULL;
