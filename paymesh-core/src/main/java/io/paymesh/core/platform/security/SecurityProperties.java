package io.paymesh.core.platform.security;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("paymesh.security")
public record SecurityProperties(
        @NotNull @Size(min = 32, message = "JWT_SECRET must be at least 32 characters") String jwtSecret,
        @NotNull Duration tokenTtl,
        @Min(1) int authRequestsPerMinute,
        @Min(1) int paymentRequestsPerMinute,
        String adminEmail,
        String adminPassword) {

    @Override
    public String toString() {
        return "SecurityProperties[secrets hidden]";
    }
}
