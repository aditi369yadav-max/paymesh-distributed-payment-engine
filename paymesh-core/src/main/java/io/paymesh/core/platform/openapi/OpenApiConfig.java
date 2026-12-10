package io.paymesh.core.platform.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Gives Swagger UI an "Authorize" button for the login token. */
@Configuration
class OpenApiConfig {

    @Bean
    OpenAPI paymeshApi() {
        return new OpenAPI()
                .info(new Info().title("PayMesh API").version("v1")
                        .description("Simulation only. No real banks or money. Amounts are in paise."))
                .components(new Components().addSecuritySchemes("bearer", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
