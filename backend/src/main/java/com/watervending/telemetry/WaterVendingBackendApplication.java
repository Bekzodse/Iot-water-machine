package com.watervending.telemetry;

import com.watervending.telemetry.config.AlertProperties;
import com.watervending.telemetry.config.MqttProperties;
import com.watervending.telemetry.config.PricingProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({MqttProperties.class, AlertProperties.class, PricingProperties.class})
public class WaterVendingBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(WaterVendingBackendApplication.class, args);
    }
}
