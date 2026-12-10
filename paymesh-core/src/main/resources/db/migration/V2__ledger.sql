CREATE TABLE ledger_transactions (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    public_id      CHAR(36)    CHARACTER SET ascii NOT NULL,
    kind           VARCHAR(10) NOT NULL,
    reference_type VARCHAR(16) NOT NULL,
    reference_id   VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    currency       CHAR(3)     CHARACTER SET ascii NOT NULL,
    created_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    -- non-null only for compensations, so one reference cannot be both refunded and reversed
    compensation_ref VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (IF(kind IN ('REFUND', 'REVERSAL'), reference_id, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uq_ledger_tx_public_id (public_id),
    UNIQUE KEY uq_ledger_tx_reference (reference_type, reference_id, kind),
    UNIQUE KEY uq_ledger_tx_compensation (reference_type, compensation_ref),
    CONSTRAINT ck_ledger_tx_kind CHECK (kind IN ('FUNDING', 'CAPTURE', 'REFUND', 'REVERSAL'))
) ENGINE = InnoDB;

CREATE TABLE ledger_entries (
    id                    BIGINT      NOT NULL AUTO_INCREMENT,
    ledger_transaction_id BIGINT      NOT NULL,
    line_no               SMALLINT    NOT NULL,
    account_id            BIGINT      NOT NULL,
    side                  VARCHAR(6)  NOT NULL,
    amount_minor          BIGINT      NOT NULL,
    created_at            DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_entries_line (ledger_transaction_id, line_no),
    KEY ix_entries_account (account_id, id),
    CONSTRAINT fk_entries_tx FOREIGN KEY (ledger_transaction_id) REFERENCES ledger_transactions (id),
    CONSTRAINT fk_entries_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT ck_entries_side CHECK (side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ck_entries_amount CHECK (amount_minor > 0)
) ENGINE = InnoDB;

CREATE TRIGGER trg_ledger_tx_no_update BEFORE UPDATE ON ledger_transactions
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_transactions is append-only';
CREATE TRIGGER trg_ledger_tx_no_delete BEFORE DELETE ON ledger_transactions
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_transactions is append-only';
CREATE TRIGGER trg_ledger_entries_no_update BEFORE UPDATE ON ledger_entries
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries is append-only';
CREATE TRIGGER trg_ledger_entries_no_delete BEFORE DELETE ON ledger_entries
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries is append-only';
