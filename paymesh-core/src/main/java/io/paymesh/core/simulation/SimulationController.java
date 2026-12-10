package io.paymesh.core.simulation;

import io.paymesh.core.auth.AuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exists only when SIMULATION_ENABLED=true. ADMIN only. */
@RestController
@RequestMapping("/api/v1/simulation")
@ConditionalOnProperty(name = "paymesh.simulation.enabled", havingValue = "true")
public class SimulationController {

    public record FundRequest(
            @NotNull @Positive @Max(1_000_000_000L) Long amountMinor,
            @NotNull @Pattern(regexp = "[A-Za-z0-9._-]{1,64}") String reference) {
    }

    public record FundResponse(String transactionId) {
    }

    private final FundingService funding;
    private final AuthService auth;

    SimulationController(FundingService funding, AuthService auth) {
        this.funding = funding;
        this.auth = auth;
    }

    @PostMapping("/accounts/{accountId}/fund")
    public ResponseEntity<FundResponse> fund(
            @PathVariable String accountId,
            @Valid @RequestBody FundRequest body,
            @AuthenticationPrincipal Jwt jwt) {
        FundingService.Result result = funding.fund(
                accountId, body.amountMinor(), body.reference(), auth.byPublicId(jwt.getSubject()).getId());
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(new FundResponse(result.transactionId()));
    }
}
