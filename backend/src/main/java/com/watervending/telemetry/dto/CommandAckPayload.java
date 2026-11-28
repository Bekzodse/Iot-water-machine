package com.watervending.telemetry.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Inbound MQTT ACK payload from {@code vending/{device_id}/ack}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CommandAckPayload(
        @JsonProperty("command_id") String commandId,
        @JsonProperty("device_id") String deviceId,
        @JsonProperty("action") String action,
        @JsonProperty("status") String status,
        @JsonProperty("message") String message,
        @JsonProperty("timestamp") Instant timestamp
) {
}
