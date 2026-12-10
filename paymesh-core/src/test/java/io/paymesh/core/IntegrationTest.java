package io.paymesh.core;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.MySQLContainer;

/**
 * The real application against a real MySQL, including every migration. One container and one
 * application context are shared by all subclasses, so tests must use their own emails and IPs.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class IntegrationTest {

    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withCommand("--log-bin-trust-function-creators=1");

    static {
        MYSQL.start();   // stopped by Testcontainers when the JVM exits
    }

    protected static final String ADMIN_EMAIL = "admin@example.test";
    protected static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    protected static final String PASSWORD = "a-long-test-password";
    private static final String JWT_SECRET = UUID.randomUUID().toString() + UUID.randomUUID();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("paymesh.security.jwt-secret", () -> JWT_SECRET);
        registry.add("paymesh.security.admin-email", () -> ADMIN_EMAIL);
        registry.add("paymesh.security.admin-password", () -> ADMIN_PASSWORD);
        registry.add("paymesh.simulation.enabled", () -> "true");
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
}
