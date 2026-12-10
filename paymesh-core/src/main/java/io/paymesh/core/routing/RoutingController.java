package io.paymesh.core.routing;

import io.paymesh.core.auth.AuthService;
import io.paymesh.core.platform.audit.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/routing")
public class RoutingController {

    public record Providers(StrategyName strategy, List<ProviderRouting.ProviderView> providers) {
    }

    public record StrategyRequest(@NotNull StrategyName strategy) {
    }

    private final ProviderRouting routing;
    private final AuthService auth;
    private final AuditLog audit;

    RoutingController(ProviderRouting routing, AuthService auth, AuditLog audit) {
        this.routing = routing;
        this.auth = auth;
        this.audit = audit;
    }

    @GetMapping("/providers")
    public Providers providers() {
        return new Providers(routing.strategy(), routing.providers());
    }

    @GetMapping("/metrics")
    public List<ProviderRouting.ProviderMetrics> metrics() {
        return routing.metrics();
    }

    @PutMapping("/strategy")
    public StrategyRequest strategy(@Valid @RequestBody StrategyRequest body, @AuthenticationPrincipal Jwt jwt) {
        routing.setStrategy(body.strategy());
        audit.record(auth.byPublicId(jwt.getSubject()).getId(), "SET_ROUTING_STRATEGY", "ROUTING",
                body.strategy().name());
        return body;
    }
}
