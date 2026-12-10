CREATE TABLE outbox_events (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    event_id          CHAR(36)     CHARACTER SET ascii NOT NULL,
    topic             VARCHAR(64)  NOT NULL,
    event_type        VARCHAR(40)  NOT NULL,
    aggregate_id      VARCHAR(64)  NOT NULL,
    aggregate_version INT          NOT NULL,
    payload           JSON         NOT NULL,
    created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    published_at      DATETIME(6)  NULL,
    publish_attempts  INT          NOT NULL DEFAULT 0,
    next_attempt_at   DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_outbox_event_id (event_id),
    KEY ix_outbox_unpublished (published_at, next_attempt_at, id)
) ENGINE = InnoDB;

CREATE TABLE processed_events (
    consumer_group VARCHAR(64) NOT NULL,
    event_id       CHAR(36)    CHARACTER SET ascii NOT NULL,
    processed_at   DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (consumer_group, event_id)
) ENGINE = InnoDB;

CREATE TABLE provider_settlement_records (
    id                 BIGINT      NOT NULL AUTO_INCREMENT,
    provider_id        BIGINT      NOT NULL,
    provider_reference VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    amount_minor       BIGINT      NOT NULL,
    currency           CHAR(3)     CHARACTER SET ascii NOT NULL,
    status             VARCHAR(16) NOT NULL,
    settled_at         DATETIME(6) NOT NULL,
    imported_at        DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_settlement_reference (provider_id, provider_reference),
    CONSTRAINT fk_settlement_provider FOREIGN KEY (provider_id) REFERENCES payment_providers (id)
) ENGINE = InnoDB;

CREATE TABLE reconciliation_reports (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    public_id      CHAR(36)    CHARACTER SET ascii NOT NULL,
    status         VARCHAR(10) NOT NULL,
    checked_count  INT         NOT NULL DEFAULT 0,
    mismatch_count INT         NOT NULL DEFAULT 0,
    started_at     DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    completed_at   DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_recon_public_id (public_id),
    CONSTRAINT ck_recon_status CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
) ENGINE = InnoDB;

CREATE TABLE reconciliation_items (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    report_id     BIGINT      NOT NULL,
    finding_type  VARCHAR(32) NOT NULL,
    resource_type VARCHAR(16) NOT NULL,
    resource_id   VARCHAR(64) NOT NULL,
    detail        JSON        NOT NULL,
    PRIMARY KEY (id),
    KEY ix_recon_items_report (report_id, id),
    CONSTRAINT fk_recon_items_report FOREIGN KEY (report_id) REFERENCES reconciliation_reports (id)
) ENGINE = InnoDB;

CREATE TABLE audit_logs (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    actor_user_id BIGINT      NULL,
    action        VARCHAR(40) NOT NULL,
    resource_type VARCHAR(24) NOT NULL,
    resource_id   VARCHAR(64) NOT NULL,
    detail        JSON        NULL,
    created_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY ix_audit_resource (resource_type, resource_id, id),
    CONSTRAINT fk_audit_actor FOREIGN KEY (actor_user_id) REFERENCES users (id)
) ENGINE = InnoDB;

CREATE TRIGGER trg_audit_no_update BEFORE UPDATE ON audit_logs
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_logs is append-only';
CREATE TRIGGER trg_audit_no_delete BEFORE DELETE ON audit_logs
    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_logs is append-only';
