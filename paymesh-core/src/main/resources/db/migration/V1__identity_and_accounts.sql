CREATE TABLE users (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    public_id     CHAR(36)     CHARACTER SET ascii NOT NULL,
    email         VARCHAR(254) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(16)  NOT NULL,
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_users_public_id (public_id),
    UNIQUE KEY uq_users_email (email),
    CONSTRAINT ck_users_role CHECK (role IN ('CUSTOMER', 'MERCHANT', 'OPERATOR', 'ADMIN', 'OBSERVER'))
) ENGINE = InnoDB;

CREATE TABLE accounts (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    public_id      CHAR(36)    CHARACTER SET ascii NOT NULL,
    owner_user_id  BIGINT      NULL,
    type           VARCHAR(20) NOT NULL,
    currency       CHAR(3)     CHARACTER SET ascii NOT NULL,
    normal_side    VARCHAR(6)  NOT NULL,
    allow_negative BOOLEAN     NOT NULL DEFAULT FALSE,
    status         VARCHAR(8)  NOT NULL DEFAULT 'ACTIVE',
    created_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_accounts_public_id (public_id),
    UNIQUE KEY uq_accounts_owner_type_currency (owner_user_id, type, currency),
    UNIQUE KEY uq_accounts_id_negative (id, allow_negative),
    CONSTRAINT fk_accounts_owner FOREIGN KEY (owner_user_id) REFERENCES users (id),
    CONSTRAINT ck_accounts_type CHECK (type IN ('CUSTOMER_WALLET', 'MERCHANT', 'SYSTEM_CASH')),
    CONSTRAINT ck_accounts_side CHECK (normal_side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ck_accounts_status CHECK (status IN ('ACTIVE', 'FROZEN'))
) ENGINE = InnoDB;

-- Projection of the ledger, updated in the same transaction as the entries.
-- allow_negative is copied here (and pinned by the composite FK) so the CHECK can see it.
CREATE TABLE account_balances (
    account_id     BIGINT      NOT NULL,
    allow_negative BOOLEAN     NOT NULL,
    posted_minor   BIGINT      NOT NULL DEFAULT 0,
    held_minor     BIGINT      NOT NULL DEFAULT 0,
    updated_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (account_id),
    CONSTRAINT fk_balances_account FOREIGN KEY (account_id, allow_negative)
        REFERENCES accounts (id, allow_negative),
    CONSTRAINT ck_balances_held CHECK (held_minor >= 0),
    CONSTRAINT ck_balances_no_overdraft CHECK (allow_negative = TRUE OR posted_minor - held_minor >= 0)
) ENGINE = InnoDB;
