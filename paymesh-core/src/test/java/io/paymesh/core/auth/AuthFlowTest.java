package io.paymesh.core.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.paymesh.core.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AuthFlowTest extends IntegrationTest {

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
}
