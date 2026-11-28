package com.watervending.telemetry.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Immediate response returned when a command is persisted as PENDING and published to MQTT")
public record CommandResponse(
        @Schema(description = "Generated UUID correlation identifier", example = "550e8400-e29b-41d4-a716-446655440000")
        String commandId,
        @Schema(example = "vending-01")
        String deviceId,
        @Schema(example = "LOCK")
        String action,
        @Schema(description = "Initial command lifecycle status", example = "PENDING")
        String status,
        Instant timestamp
) {
}
