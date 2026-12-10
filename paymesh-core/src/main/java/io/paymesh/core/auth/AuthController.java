package io.paymesh.core.auth;

import io.paymesh.core.platform.ratelimit.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    /** The only roles a member of the public can give themselves. */
    public enum AccountType { CUSTOMER, MERCHANT }

    public record RegisterRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 12, max = 72) String password,
            @NotNull AccountType accountType) {
        @Override
        public String toString() {
            return "RegisterRequest[redacted]";
        }
    }

    public record LoginRequest(
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 72) String password) {
        @Override
        public String toString() {
            return "LoginRequest[redacted]";
        }
    }

    public record UserResponse(String userId, String email, Role role) {
        static UserResponse of(User user) {
            return new UserResponse(user.getPublicId(), user.getEmail(), user.getRole());
        }
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresInSeconds) {
    }

    private final AuthService auth;
    private final TokenService tokens;
    private final RateLimiter rateLimiter;

    AuthController(AuthService auth, TokenService tokens, RateLimiter rateLimiter) {
        this.auth = auth;
        this.tokens = tokens;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest body, HttpServletRequest request) {
        rateLimiter.checkAuth("register-ip:" + request.getRemoteAddr());
        Role role = Role.valueOf(body.accountType().name());
        return UserResponse.of(auth.register(body.email(), body.password(), role));
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest body, HttpServletRequest request) {
        rateLimiter.checkAuth("login-ip:" + request.getRemoteAddr());
        rateLimiter.checkAuth("login-email:" + AuthService.normalise(body.email()));
        User user = auth.authenticate(body.email(), body.password());
        return new TokenResponse(tokens.issue(user), "Bearer", tokens.ttlSeconds());
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return UserResponse.of(auth.byPublicId(jwt.getSubject()));
    }
}
