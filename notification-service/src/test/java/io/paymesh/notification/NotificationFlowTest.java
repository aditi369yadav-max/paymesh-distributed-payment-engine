package io.paymesh.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest
class NotificationFlowTest {

    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withCommand("--log-bin-trust-function-creators=1");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.0");

    static {
        MYSQL.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.flyway.locations",
                () -> "filesystem:../paymesh-core/src/main/resources/db/migration");
    }

    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired JdbcTemplate jdbc;

    @Test
    void aRedeliveredEventNotifiesOnce() throws Exception {
        String payment = UUID.randomUUID().toString();
        String succeeded = event(UUID.randomUUID().toString(), "PaymentSucceeded", payment);

        send(payment, event(UUID.randomUUID().toString(), "PaymentProcessing", payment));
        send(payment, succeeded);
        send(payment, succeeded);
        // same key, so same partition: once this one is handled, the duplicate has been too
        send(payment, event(UUID.randomUUID().toString(), "PaymentFailed", payment));

        await(() -> notifications(payment, "%failed") == 1);
        assertEquals(1, notifications(payment, "%succeeded"));
        assertEquals(2, notifications(payment, "%"));
    }

    @Test
    void anUnreadableEventGoesToTheDeadLetterTopic() throws Exception {
        String key = UUID.randomUUID().toString();
        send(key, "this is not json");

        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        boolean parked = false;
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("paymesh.payments.v1.DLT"));
            long deadline = System.currentTimeMillis() + 30_000;
            while (!parked && System.currentTimeMillis() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(500))) {
                    parked |= key.equals(record.key());
                }
            }
        }
        assertTrue(parked);
    }

    private void send(String key, String value) throws Exception {
        kafka.send("paymesh.payments.v1", key, value).get();
    }

    private static String event(String id, String type, String payment) {
        return "{\"eventId\":\"" + id + "\",\"eventType\":\"" + type + "\",\"aggregateId\":\"" + payment + "\"}";
    }

    private int notifications(String payment, String like) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE payment_id = ? AND message LIKE ?",
                Integer.class, payment, like);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!condition.getAsBoolean()) {
            assertTrue(System.currentTimeMillis() < deadline, "timed out");
            Thread.sleep(200);
        }
    }
}
