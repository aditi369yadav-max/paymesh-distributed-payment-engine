package io.paymesh.core.payment;

import io.paymesh.core.auth.AuthService;
import io.paymesh.core.auth.User;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.platform.ratelimit.RateLimiter;
import io.paymesh.domain.payment.PaymentStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    public record CreatePaymentRequest(
            @NotBlank String payerAccountId,
            @NotBlank String payeeAccountId,
            @NotNull @Positive @Max(1_000_000_000L) Long amountMinor,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {
    }

    public record PaymentResponse(
            String paymentId, PaymentStatus status, String failureCode, String payerAccountId,
            String payeeAccountId, long amountMinor, String currency, Instant createdAt) {
        static PaymentResponse of(Payment p) {
            return new PaymentResponse(p.publicId(), p.status(), p.failureCode(), p.payerPublicId(),
                    p.payeePublicId(), p.amountMinor(), p.currency(), p.createdAt());
        }
    }

    /** {@code nextCursor} is null on the last page. */
    public record PaymentPage(List<PaymentResponse> items, Long nextCursor) {
    }

    private final PaymentService payments;
    private final AuthService auth;
    private final RateLimiter rateLimiter;

    PaymentController(PaymentService payments, AuthService auth, RateLimiter rateLimiter) {
        this.payments = payments;
        this.auth = auth;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> create(
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CreatePaymentRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        rateLimiter.checkPayment(jwt.getSubject());
        PaymentService.Result result = payments.create(current(jwt), body.payerAccountId(), body.payeeAccountId(),
                body.amountMinor(), body.currency(), checked(key));
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(PaymentResponse.of(result.payment()));
    }

    @PostMapping("/{paymentId}/refund")
    public PaymentResponse refund(
            @PathVariable String paymentId,
            @RequestHeader("Idempotency-Key") String key,
            @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(payments.refund(current(jwt), paymentId, checked(key)).payment());
    }

    @GetMapping("/{paymentId}")
    public PaymentResponse get(@PathVariable String paymentId, @AuthenticationPrincipal Jwt jwt) {
        return PaymentResponse.of(payments.get(current(jwt), paymentId));
    }

    @GetMapping("/{paymentId}/attempts")
    public List<Attempt> attempts(@PathVariable String paymentId) {
        return payments.attempts(paymentId);
    }

    @GetMapping
    public PaymentPage history(
            @RequestParam(required = false) Long cursor,
            @RequestParam(defaultValue = "20") int limit,
            @AuthenticationPrincipal Jwt jwt) {
        if (limit < 1 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "limit must be 1 to 100");
        }
        List<Payment> rows = payments.history(current(jwt), cursor == null ? Long.MAX_VALUE : cursor, limit + 1);
        Long next = rows.size() > limit ? rows.get(limit - 1).id() : null;
        return new PaymentPage(rows.stream().limit(limit).map(PaymentResponse::of).toList(), next);
    }

    private static String checked(String key) {
        if (!KEY.matcher(key).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid Idempotency-Key");
        }
        return key;
    }

    private User current(Jwt jwt) {
        return auth.byPublicId(jwt.getSubject());
    }
}
