CREATE TABLE payment_providers (
    id               BIGINT      NOT NULL AUTO_INCREMENT,
    code             VARCHAR(16) CHARACTER SET ascii NOT NULL,
    display_name     VARCHAR(64) NOT NULL,
    enabled          BOOLEAN     NOT NULL DEFAULT TRUE,
    weight           INT         NOT NULL,
    min_amount_minor BIGINT      NOT NULL,
    max_amount_minor BIGINT      NOT NULL,
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_providers_code (code),
    CONSTRAINT ck_providers_weight CHECK (weight >= 0),
    CONSTRAINT ck_providers_limits CHECK (min_amount_minor > 0 AND max_amount_minor >= min_amount_minor)
) ENGINE = InnoDB;

CREATE TABLE payment_transactions (
    id               BIGINT      NOT NULL AUTO_INCREMENT,
    public_id        CHAR(36)    CHARACTER SET ascii NOT NULL,
    user_id          BIGINT      NOT NULL,
    payer_account_id BIGINT      NOT NULL,
    payee_account_id BIGINT      NOT NULL,
    amount_minor     BIGINT      NOT NULL,
    currency         CHAR(3)     CHARACTER SET ascii NOT NULL,
    status           VARCHAR(12) NOT NULL,
    failure_code     VARCHAR(40) NULL,
    hold_active      BOOLEAN     NOT NULL DEFAULT FALSE,
    next_action_at   DATETIME(6) NULL,
    lease_until      DATETIME(6) NULL,
    version          INT         NOT NULL DEFAULT 0,
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_payments_public_id (public_id),
    KEY ix_payments_due (status, next_action_at),
    KEY ix_payments_user (user_id, id),
    KEY ix_payments_payer (payer_account_id, id),
    KEY ix_payments_payee (payee_account_id, id),
    CONSTRAINT fk_payments_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_payments_payer FOREIGN KEY (payer_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_payments_payee FOREIGN KEY (payee_account_id) REFERENCES accounts (id),
    CONSTRAINT ck_payments_amount CHECK (amount_minor > 0),
    CONSTRAINT ck_payments_parties CHECK (payer_account_id <> payee_account_id),
    CONSTRAINT ck_payments_status CHECK (status IN
        ('CREATED', 'PENDING', 'PROCESSING', 'UNKNOWN', 'SUCCESS', 'FAILED', 'REVERSED', 'REFUNDED')),
    CONSTRAINT ck_payments_terminal_hold CHECK
        (hold_active = FALSE OR status IN ('CREATED', 'PENDING', 'PROCESSING', 'UNKNOWN'))
) ENGINE = InnoDB;

CREATE TABLE payment_attempts (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    payment_id         BIGINT      NOT NULL,
    attempt_no         SMALLINT    NOT NULL,
    provider_id        BIGINT      NOT NULL,
    provider_reference VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    outcome            VARCHAR(10) NOT NULL DEFAULT 'IN_FLIGHT',
    error_code         VARCHAR(40) NULL,
    latency_ms         INT         NULL,
    started_at         DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    completed_at       DATETIME(6) NULL,
    -- database-level guards: at most one live and at most one successful attempt per payment
    live_payment_id    BIGINT GENERATED ALWAYS AS (IF(outcome IN ('IN_FLIGHT', 'UNKNOWN'), payment_id, NULL)) STORED,
    success_payment_id BIGINT GENERATED ALWAYS AS (IF(outcome = 'SUCCESS', payment_id, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uq_attempts_number (payment_id, attempt_no),
    UNIQUE KEY uq_attempts_reference (provider_reference),
    UNIQUE KEY uq_attempts_live (live_payment_id),
    UNIQUE KEY uq_attempts_success (success_payment_id),
    KEY ix_attempts_provider_time (provider_id, started_at),
    CONSTRAINT fk_attempts_payment FOREIGN KEY (payment_id) REFERENCES payment_transactions (id),
    CONSTRAINT fk_attempts_provider FOREIGN KEY (provider_id) REFERENCES payment_providers (id),
    CONSTRAINT ck_attempts_outcome CHECK (outcome IN
        ('IN_FLIGHT', 'SUCCESS', 'DECLINED', 'REJECTED', 'NOT_SENT', 'UNKNOWN', 'VOIDED'))
) ENGINE = InnoDB;

CREATE TABLE idempotency_records (
    user_id      BIGINT       NOT NULL,
    operation    VARCHAR(16)  NOT NULL,
    idem_key     VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64)     CHARACTER SET ascii NOT NULL,
    resource_id  CHAR(36)     CHARACTER SET ascii NOT NULL,
    created_at   DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id, operation, idem_key),
    CONSTRAINT fk_idem_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT ck_idem_operation CHECK (operation IN ('CREATE_PAYMENT', 'REFUND_PAYMENT'))
) ENGINE = InnoDB;
