package io.paymesh.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The real application against a real MySQL, including every migration. One container and one
 * application context are shared by all subclasses, so tests must use their own emails and IPs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability(tracing = false)   // tests switch metrics export off by default
@Import(FakeBanks.Config.class)
public abstract class IntegrationTest {

    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withCommand("--log-bin-trust-function-creators=1");

    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.0");

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        REDIS.start();
        MYSQL.start();   // all stopped by Testcontainers when the JVM exits
        KAFKA.start();
    }

    protected static final String ADMIN_EMAIL = "admin@example.test";
    protected static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    protected static final String PASSWORD = "a-long-test-password";
    private static final String JWT_SECRET = UUID.randomUUID().toString() + UUID.randomUUID();

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static String cachedAdminToken;

    protected record Wallet(String token, String accountId) {
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("paymesh.security.jwt-secret", () -> JWT_SECRET);
        registry.add("paymesh.security.admin-email", () -> ADMIN_EMAIL);
        registry.add("paymesh.security.admin-password", () -> ADMIN_PASSWORD);
        registry.add("paymesh.simulation.enabled", () -> "true");
        registry.add("paymesh.execution.enabled", () -> "false");   // tests drive the executor
        registry.add("paymesh.execution.retry-delay", () -> "2ms");
        registry.add("paymesh.outbox.enabled", () -> "false");   // tests drive the relay
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper mapper;
    @Autowired protected JdbcTemplate jdbc;

    protected ResultActions register(String email, String password, String type, String ip) throws Exception {
        return send("/api/v1/auth/register", Map.of("email", email, "password", password, "accountType", type), ip);
    }

    protected ResultActions login(String email, String password, String ip) throws Exception {
        return send("/api/v1/auth/login", Map.of("email", email, "password", password), ip);
    }

    protected String token(String email, String password, String ip) throws Exception {
        String json = login(email, password, ip).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(json).get("accessToken").asText();
    }

    private ResultActions send(String path, Map<String, String> body, String ip) throws Exception {
        return mvc.perform(post(path)
                .with(request -> {
                    request.setRemoteAddr(ip);   // each test gets its own rate-limit bucket
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body)));
    }

    protected void assertBooksAreConsistent() {
        assertEquals(0, jdbc.queryForList("""
                SELECT ledger_transaction_id FROM ledger_entries
                GROUP BY ledger_transaction_id
                HAVING SUM(CASE side WHEN 'DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0
                """).size(), "unbalanced journals");
        assertEquals(0, jdbc.queryForList("""
                SELECT a.id FROM accounts a
                JOIN account_balances b ON b.account_id = a.id
                LEFT JOIN ledger_entries e ON e.account_id = a.id
                GROUP BY a.id, a.normal_side, b.posted_minor
                HAVING b.posted_minor <> COALESCE(SUM(
                    CASE WHEN e.side = a.normal_side THEN e.amount_minor ELSE -e.amount_minor END), 0)
                """).size(), "balances that disagree with the ledger");
    }

    protected <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        List<T> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }

    protected Wallet wallet(String type) throws Exception {
        int n = SEQUENCE.incrementAndGet();
        String email = "user-" + n + "@example.test";
        String ip = "10.1." + (n / 250) + "." + (n % 250 + 1);
        register(email, PASSWORD, type, ip).andExpect(status().isCreated());
        String token = token(email, PASSWORD, ip);
        String json = openAccount(token).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new Wallet(token, mapper.readTree(json).get("accountId").asText());
    }

    protected ResultActions openAccount(String token) throws Exception {
        return mvc.perform(post("/api/v1/accounts")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currency\":\"INR\"}"));
    }

    protected ResultActions balance(Wallet wallet) throws Exception {
        return mvc.perform(get("/api/v1/accounts/" + wallet.accountId() + "/balance")
                .header("Authorization", bearer(wallet.token())))
                .andExpect(status().isOk());
    }

    protected ResultActions fund(String token, String accountId, long amount, String reference) throws Exception {
        return mvc.perform(post("/api/v1/simulation/accounts/" + accountId + "/fund")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountMinor\":" + amount + ",\"reference\":\"" + reference + "\"}"));
    }

    protected String adminToken() throws Exception {
        if (cachedAdminToken == null) {
            cachedAdminToken = token(ADMIN_EMAIL, ADMIN_PASSWORD, "10.2.0.1");
        }
        return cachedAdminToken;
    }

    protected long internalId(String accountId) {
        return jdbc.queryForObject("SELECT id FROM accounts WHERE public_id = ?", Long.class, accountId);
    }

    protected static String bearer(String token) {
        return "Bearer " + token;
    }
}
