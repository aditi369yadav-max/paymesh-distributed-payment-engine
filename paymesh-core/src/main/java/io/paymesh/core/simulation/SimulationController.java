package io.paymesh.core.simulation;

import io.paymesh.core.auth.AuthService;
import io.paymesh.core.platform.audit.AuditLog;
import io.paymesh.core.platform.error.ApiException;
import io.paymesh.core.provider.ProviderGateway;
import io.paymesh.core.routing.ProviderRouting;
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
import org.springframework.web.bind.annotation.RequestParam;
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
    private final ProviderGateway providers;
    private final ProviderRouting routing;
    private final AuditLog audit;

    SimulationController(FundingService funding, AuthService auth, ProviderGateway providers,
            ProviderRouting routing, AuditLog audit) {
        this.funding = funding;
        this.auth = auth;
        this.providers = providers;
        this.routing = routing;
        this.audit = audit;
    }

    public enum FailureMode { DOWN, TIMEOUT, ERROR }

    @PostMapping("/providers/{code}/failure")
    public void fail(@PathVariable String code, @RequestParam(defaultValue = "DOWN") FailureMode mode,
            @AuthenticationPrincipal Jwt jwt) {
        told(providers.injectFailure(known(code), mode.name()));
        routing.refreshHealth();
        audit(jwt, "INJECT_" + mode.name(), code);
    }

    @PostMapping("/providers/{code}/recovery")
    public void recover(@PathVariable String code, @AuthenticationPrincipal Jwt jwt) {
        told(providers.recover(known(code)));
        routing.refreshHealth();
        audit(jwt, "RECOVER_PROVIDER", code);
    }

    /** Alters the simulated bank's own record. PayMesh's payments and ledger are not touched. */
    @PostMapping("/providers/{code}/settlements/{reference}/tamper")
    public void tamper(@PathVariable String code, @PathVariable String reference, @RequestParam long amountMinor,
            @AuthenticationPrincipal Jwt jwt) {
        if (!reference.matches("[A-Za-z0-9-]{1,64}") || amountMinor < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid reference or amount");
        }
        told(providers.tamperSettlement(known(code), reference, amountMinor));
        audit(jwt, "TAMPER_SETTLEMENT", code);
    }

    /** Restores the banks and forgets what routing learned. Payments and the ledger are untouched. */
    @PostMapping("/reset")
    public void reset(@AuthenticationPrincipal Jwt jwt) {
        told(providers.reset());
        routing.reset();
        audit(jwt, "RESET_SIMULATION", "ALL");
    }

    private String known(String code) {
        if (routing.providers().stream().noneMatch(p -> p.code().equals(code))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PROVIDER_NOT_FOUND", "No such provider");
        }
        return code;
    }

    private static void told(boolean ok) {
        if (!ok) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "SIMULATOR_UNREACHABLE", "The simulator did not answer");
        }
    }

    private void audit(Jwt jwt, String action, String code) {
        audit.record(auth.byPublicId(jwt.getSubject()).getId(), action, "PROVIDER", code);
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
