-- how many times in a row we have waited (no provider, or no answer yet); drives backoff
ALTER TABLE payment_transactions ADD COLUMN check_count INT NOT NULL DEFAULT 0;
