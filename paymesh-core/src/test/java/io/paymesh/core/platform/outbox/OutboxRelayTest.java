package io.paymesh.core.platform.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import io.paymesh.core.IntegrationTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class OutboxRelayTest extends IntegrationTest {

    @Autowired OutboxRelay relay;
    @Autowired JdbcClient client;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void committedEventsReachKafkaAndAreMarked() throws Exception {
        String aggregate = insertEvent();

        while (relay.publishBatch() > 0) {
            // drain whatever other tests left behind as well
        }

        assertEquals(0, unpublished(aggregate));
        List<JsonNode> events = read("paymesh.payments.v1", aggregate);
        assertEquals(1, events.size());
        assertEquals("PaymentSucceeded", events.get(0).get("eventType").asText());
        assertEquals(aggregate, events.get(0).get("payload").get("paymentId").asText());
    }

    @Test
    @SuppressWarnings("unchecked")
    void whileTheBrokerIsDownEventsStayInTheDatabase() {
        String aggregate = insertEvent();
        // keep this row first in line, ahead of anything other tests left behind
        jdbc.update("UPDATE outbox_events SET next_attempt_at = '2000-01-01' WHERE aggregate_id = ?", aggregate);
        KafkaTemplate<String, String> broken = mock(KafkaTemplate.class);
        when(broken.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        int published = new OutboxRelay(client, broken, mapper, transactionManager).publishBatch();

        assertEquals(0, published);
        assertEquals(1, unpublished(aggregate));
        assertTrue(jdbc.queryForObject("SELECT publish_attempts FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, aggregate) > 0);
    }

    private String insertEvent() {
        String aggregate = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO outbox_events (event_id, topic, event_type, aggregate_id, aggregate_version, payload) "
                        + "VALUES (?, 'paymesh.payments.v1', 'PaymentSucceeded', ?, 1, JSON_OBJECT('paymentId', ?))",
                UUID.randomUUID().toString(), aggregate, aggregate);
        return aggregate;
    }

    private int unpublished(String aggregate) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND published_at IS NULL",
                Integer.class, aggregate);
    }

    private List<JsonNode> read(String topic, String key) throws Exception {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<JsonNode> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 20_000;
            while (found.isEmpty() && System.currentTimeMillis() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        found.add(mapper.readTree(record.value()));
                    }
                }
            }
        }
        return found;
    }
}
