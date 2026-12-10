package io.paymesh.core.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ProviderConfig {

    @Bean
    ProviderGateway providerGateway(ProviderProperties properties, ObjectMapper mapper) {
        return new HttpProviderGateway(
                properties.baseUrl(), properties.connectTimeout(), properties.readTimeout(), mapper);
    }
}
