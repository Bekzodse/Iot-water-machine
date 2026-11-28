package com.watervending.telemetry.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Canonical MQTT alert payload published to {@code vending/{device_id}/alert}.
 */
public record AlertPayload(
        @JsonProperty("device_id") String deviceId,
        @JsonProperty("type") String type,
        @JsonProperty("message") String message,
        @JsonProperty("value") Double value,
        @JsonProperty("timestamp") Instant timestamp
) {
}
