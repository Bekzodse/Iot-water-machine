package com.watervending.telemetry.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TelemetryPayload(
        @JsonProperty("device_id") String deviceId,
        @JsonProperty("water_level") Double waterLevel,
        @JsonProperty("tds") Double tds,
        @JsonProperty("temperature") Double temperature,
        @JsonProperty("liters_sold") Double litersSold,
        @JsonProperty("locked") Boolean locked,
        @JsonProperty("uptime_sec") Long uptimeSec,
        @JsonProperty("timestamp") Instant timestamp,
        @JsonProperty("sensor_error") Boolean sensorError,
        @JsonProperty("buffered") Boolean buffered,
        @JsonProperty("lat") Double lat,
        @JsonProperty("lng") Double lng
) {
    public TelemetryPayload(
            String deviceId,
            Double waterLevel,
            Double tds,
            Double temperature,
            Double litersSold,
            Boolean locked,
            Long uptimeSec,
            Instant timestamp,
            Boolean sensorError,
            Boolean buffered
    ) {
        this(deviceId, waterLevel, tds, temperature, litersSold, locked, uptimeSec, timestamp, sensorError, buffered, null, null);
    }
}
