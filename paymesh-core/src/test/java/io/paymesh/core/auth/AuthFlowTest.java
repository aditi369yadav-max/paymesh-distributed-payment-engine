package io.paymesh.core.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Runs the real application against a real MySQL, including every migration. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AuthFlowTest {

    @Container
    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withCommand("--log-bin-trust-function-creators=1");

    private static final String ADMIN_EMAIL = "admin@example.test";
    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    private static final String PASSWORD = "a-long-test-password";

    @DynamicPropertySource
    static void secrets(DynamicPropertyRegistry registry) {
        String secret = UUID.randomUUID().toString() + UUID.randomUUID();
        registry.add("paymesh.security.jwt-secret", () -> secret);
        registry.add("paymesh.security.admin-email", () -> ADMIN_EMAIL);
        registry.add("paymesh.security.admin-password", () -> ADMIN_PASSWORD);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;

    @Test
    void registerLoginAndReadOwnProfile() throws Exception {
        register("flow@example.test", PASSWORD, "CUSTOMER", "10.0.0.1").andExpect(status().isCreated());
        String token = token("flow@example.test", PASSWORD, "10.0.0.1");

        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("flow@example.test"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }

    @Test
    void passwordIsStoredHashed() throws Exception {
        register("hash@example.test", PASSWORD, "MERCHANT", "10.0.0.2").andExpect(status().isCreated());
        String stored = jdbc.queryForObject(
                "SELECT password_hash FROM users WHERE email = 'hash@example.test'", String.class);
        assertTrue(stored.startsWith("$2"));
    }

    @Test
    void emailIsUniqueIgnoringCase() throws Exception {
        register("dup@example.test", PASSWORD, "CUSTOMER", "10.0.0.3").andExpect(status().isCreated());
        register("DUP@example.test", PASSWORD, "CUSTOMER", "10.0.0.3")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
    }

    @Test
    void nobodyCanRegisterAsAdminOrWithAWeakPassword() throws Exception {
        register("boss@example.test", PASSWORD, "ADMIN", "10.0.0.4").andExpect(status().isBadRequest());
        register("weak@example.test", "short", "CUSTOMER", "10.0.0.4")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void wrongPasswordAndUnknownEmailLookTheSame() throws Exception {
        register("real@example.test", PASSWORD, "CUSTOMER", "10.0.0.5").andExpect(status().isCreated());
        for (String email : new String[] {"real@example.test", "ghost@example.test"}) {
            login(email, "not-the-password", "10.0.0.5")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
        }
    }

    @Test
    void protectedRoutesNeedAValidToken() throws Exception {
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer not.a.token"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }

    @Test
    void metricsAreForOperationsRolesOnly() throws Exception {
        register("nosy@example.test", PASSWORD, "CUSTOMER", "10.0.0.6").andExpect(status().isCreated());
        String customer = token("nosy@example.test", PASSWORD, "10.0.0.6");
        String admin = token(ADMIN_EMAIL, ADMIN_PASSWORD, "10.0.0.6");

        mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer " + customer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
    }

    @Test
    void observerCannotWrite() throws Exception {
        String observer = tokens.issue(new User("sentinel@example.test", "unused", Role.OBSERVER));
        mvc.perform(post("/api/v1/payments").header("Authorization", "Bearer " + observer))
                .andExpect(status().isForbidden());
    }

    @Test
    void repeatedLoginAttemptsAreLimited() throws Exception {
        for (int i = 0; i < 20; i++) {
            login("guess@example.test", "wrong-password-" + i, "10.0.0.7").andExpect(status().isUnauthorized());
        }
        login("guess@example.test", "one-more", "10.0.0.7")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void migrationsSeedTheThreeBanks() {
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM payment_providers", Integer.class));
    }

    private ResultActions register(String email, String password, String type, String ip) throws Exception {
        return send("/api/v1/auth/register", Map.of("email", email, "password", password, "accountType", type), ip);
    }

    private ResultActions login(String email, String password, String ip) throws Exception {
        return send("/api/v1/auth/login", Map.of("email", email, "password", password), ip);
    }

    private String token(String email, String password, String ip) throws Exception {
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
