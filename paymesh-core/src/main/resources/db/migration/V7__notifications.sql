-- what the notification service has "sent"; the unique key is a second guard against duplicates
CREATE TABLE notifications (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    event_id   CHAR(36)     CHARACTER SET ascii NOT NULL,
    payment_id VARCHAR(64)  NOT NULL,
    message    VARCHAR(160) NOT NULL,
    created_at DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uq_notifications_event (event_id),
    KEY ix_notifications_payment (payment_id, id)
) ENGINE = InnoDB;
