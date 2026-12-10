package io.paymesh.core.platform.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Copies committed outbox rows to Kafka. Delivery is at least once: dying between the broker's
 * acknowledgement and our commit publishes the same event again, so consumers de-duplicate.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 100;
    private static final long ACK_TIMEOUT_SECONDS = 12;

    private record Row(long id, String eventId, String topic, String type, String aggregateId, int version,
            String payload, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final KafkaOperations<String, String> kafka;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;

    OutboxRelay(JdbcClient jdbc, KafkaOperations<String, String> kafka, ObjectMapper mapper,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.mapper = mapper;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** Publishes one batch and returns how many events the broker acknowledged. */
    public int publishBatch() {
        return transaction.execute(status -> {
            List<Row> rows = due();
            List<CompletableFuture<?>> sends = new ArrayList<>();
            for (Row row : rows) {
                CompletableFuture<?> send = send(row);
                sends.add(send);
                if (send.isCompletedExceptionally()) {
                    break;   // the broker is unreachable; do not wait on every remaining row
                }
            }
            int published = 0;
            for (int i = 0; i < sends.size(); i++) {
                Row row = rows.get(i);
                try {
                    sends.get(i).get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    jdbc.sql("UPDATE outbox_events SET published_at = CURRENT_TIMESTAMP(6) WHERE id = ?")
                            .param(row.id())
                            .update();
                    published++;
                } catch (ExecutionException | TimeoutException e) {
                    log.warn("could not publish event {}: {}", row.eventId(), e.toString());
                    retryLater(row.id());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return published;
        });
    }

    private List<Row> due() {
        return jdbc.sql("SELECT id, event_id, topic, event_type, aggregate_id, aggregate_version, payload, "
                        + "created_at FROM outbox_events "
                        + "WHERE published_at IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP(6) "
                        + "ORDER BY next_attempt_at, id LIMIT ? FOR UPDATE SKIP LOCKED")
                .param(BATCH)
                .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("event_id"), rs.getString("topic"),
                        rs.getString("event_type"), rs.getString("aggregate_id"), rs.getInt("aggregate_version"),
                        rs.getString("payload"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    private CompletableFuture<?> send(Row row) {
        try {
            ObjectNode event = mapper.createObjectNode()
                    .put("eventId", row.eventId())
                    .put("eventType", row.type())
                    .put("aggregateId", row.aggregateId())
                    .put("aggregateVersion", row.version())
                    .put("occurredAt", row.createdAt().toString());
            event.set("payload", mapper.readTree(row.payload()));
            return kafka.send(row.topic(), row.aggregateId(), mapper.writeValueAsString(event));
        } catch (JsonProcessingException | RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void retryLater(long id) {
        jdbc.sql("UPDATE outbox_events SET next_attempt_at = TIMESTAMPADD(SECOND, "
                        + "LEAST(60, POW(2, LEAST(publish_attempts, 6))), CURRENT_TIMESTAMP(6)), "
                        + "publish_attempts = publish_attempts + 1 WHERE id = ?")
                .param(id)
                .update();
    }
}
