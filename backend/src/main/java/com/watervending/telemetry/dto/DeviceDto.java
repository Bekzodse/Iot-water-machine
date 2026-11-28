package com.watervending.telemetry.dto;

import com.watervending.telemetry.entity.Device;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Current state, geolocation, and live analytics snapshot of a water vending machine")
public record DeviceDto(
        @Schema(example = "vending-01") String deviceId,
        @Schema(example = "Chilonzor") String location,
        @Schema(description = "GPS latitude (Tashkent)", example = "41.2858") Double latitude,
        @Schema(description = "GPS longitude (Tashkent)", example = "69.2036") Double longitude,
        @Schema(example = "ONLINE") String status,
        @Schema(description = "Remaining tank water level percentage (0-100)", example = "78.4") Double waterLevel,
        @Schema(description = "Total Dissolved Solids (ppm)", example = "42.5") Double tds,
        @Schema(description = "Internal tank water temperature (C)", example = "13.8") Double temperature,
        @Schema(description = "Cumulative liters dispensed", example = "124.5") Double litersSold,
        @Schema(example = "false") Boolean locked,
        @Schema(example = "false") Boolean sensorError,
        @Schema(example = "false") Boolean buffered,
        @Schema(example = "3620") Long uptimeSec,
        Instant lastSeen,
        @Schema(description = "Estimated consumption rate in liters/hour", example = "120.5") Double consumptionRateLitersPerHour,
        @Schema(description = "Estimated hours until empty tank (null if offline/locked/insufficient data)", example = "3.2") Double estimatedHoursRemaining,
        @Schema(description = "Estimated revenue in UZS (litersSold * pricePerLiter)", example = "62250") Long dailyRevenueUzs,
        @Schema(description = "Number of buffered offline records recovered for this machine", example = "4") Long bufferedRecordsCount
) {
    public static DeviceDto from(Device device) {
        return from(device, false, null);
    }

    public static DeviceDto from(Device device, boolean buffered) {
        return from(device, buffered, null);
    }

    public static DeviceDto from(Device device, boolean buffered, DeviceAnalyticsDto analytics) {
        return new DeviceDto(
                device.getDeviceId(),
                device.getLocation(),
                device.getLatitude(),
                device.getLongitude(),
                device.getStatus(),
                device.getWaterLevel(),
                device.getTds(),
                device.getTemperature(),
                device.getLitersSold(),
                device.getLocked(),
                Boolean.TRUE.equals(device.getSensorError()),
                buffered,
                device.getUptimeSec(),
                device.getLastSeen(),
                analytics != null ? analytics.consumptionRateLitersPerHour() : null,
                analytics != null ? analytics.estimatedHoursRemaining() : null,
                analytics != null ? analytics.dailyRevenueUzs() : null,
                analytics != null ? analytics.bufferedRecordsCount() : 0L
        );
    }
}
