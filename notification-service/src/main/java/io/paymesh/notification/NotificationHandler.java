package io.paymesh.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Kafka may deliver an event more than once. The de-duplication row and the notification are
 * written in one transaction, so the effect happens once. "Sending" here is a log line.
 */
@Component
class NotificationHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationHandler.class);
    private static final String GROUP = "notification";

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;

    NotificationHandler(JdbcClient jdbc, ObjectMapper mapper, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.transaction = transaction;
    }

    @KafkaListener(topics = "paymesh.payments.v1", groupId = GROUP)
    void on(String message) {
        JsonNode event = parse(message);
        String eventId = event.path("eventId").asText();
        String paymentId = event.path("aggregateId").asText();
        String type = event.path("eventType").asText();
        if (eventId.length() != 36 || paymentId.isEmpty() || paymentId.length() > 64 || type.isEmpty()) {
            throw new InvalidEventException("event is missing required fields");
        }
        String outcome = switch (type) {
            case "PaymentSucceeded" -> "succeeded";
            case "PaymentFailed" -> "failed";
            default -> null;   // nobody is told about intermediate states
        };
        if (outcome == null) {
            return;
        }
        String text = "Payment " + paymentId + " " + outcome;
        boolean first = Boolean.TRUE.equals(transaction.execute(status -> {
            int claimed = jdbc.sql("INSERT IGNORE INTO processed_events (consumer_group, event_id) VALUES (?, ?)")
                    .params(GROUP, eventId)
                    .update();
            if (claimed == 0) {
                return false;
            }
            jdbc.sql("INSERT INTO notifications (event_id, payment_id, message) VALUES (?, ?, ?)")
                    .params(eventId, paymentId, text)
                    .update();
            return true;
        }));
        if (first) {
            log.info("notification sent: {}", text);
        }
    }

    private JsonNode parse(String message) {
        try {
            return mapper.readTree(message);
        } catch (JsonProcessingException e) {
            throw new InvalidEventException("event is not JSON");
        }
    }
}
