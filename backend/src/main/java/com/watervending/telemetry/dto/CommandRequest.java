package com.watervending.telemetry.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "Remote command request payload")
public record CommandRequest(
        @Schema(
                description = "Command action to dispatch via MQTT",
                allowableValues = {
                        "LOCK", "UNLOCK", "REBOOT", "REFILL",
                        "SIMULATE_TDS_SPIKE", "SIMULATE_SENSOR_FAULT", "SIMULATE_DROP"
                },
                example = "LOCK"
        )
        @NotBlank(message = "action is required")
        String action
) {
}
