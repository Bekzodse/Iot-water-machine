package com.watervending.telemetry.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI waterVendingOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Smart Water Vending IoT Telemetry API")
                        .version("1.0.0")
                        .description(
                                "REST API for real-time IoT water vending machine telemetry, "
                                        + "closed-loop MQTT remote commands with ACK tracking, "
                                        + "Tashkent geolocation metadata, alert logs, and depletion/revenue analytics."
                        )
                        .contact(new Contact().name("Smart Water Vending IoT Team"))
                        .license(new License().name("MIT")));
    }
}
