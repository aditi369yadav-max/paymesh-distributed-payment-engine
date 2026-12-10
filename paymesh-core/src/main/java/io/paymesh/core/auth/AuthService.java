package io.paymesh.core.auth;

import io.paymesh.core.platform.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    /** Compared against when the email is unknown, so both failures take similar time. */
    private final String dummyHash;

    AuthService(UserRepository users, PasswordEncoder encoder) {
        this.users = users;
        this.encoder = encoder;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    public User register(String email, String password, Role role) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Password is longer than 72 bytes");
        }
        try {
            // the unique key decides, so two simultaneous registrations cannot both win
            return users.saveAndFlush(new User(normalise(email), encoder.encode(password), role));
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "That email is already registered");
        }
    }

    public User authenticate(String email, String password) {
        User user = users.findByEmail(normalise(email)).orElse(null);
        String hash = user == null ? dummyHash : user.getPasswordHash();
        boolean tooLong = password.getBytes(StandardCharsets.UTF_8).length > 72;
        if (tooLong || !encoder.matches(password, hash) || user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Email or password is incorrect");
        }
        return user;
    }

    public User byPublicId(String publicId) {
        return users.findByPublicId(publicId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Unknown user"));
    }

    boolean adminExists() {
        return users.existsByRole(Role.ADMIN);
    }

    static String normalise(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
