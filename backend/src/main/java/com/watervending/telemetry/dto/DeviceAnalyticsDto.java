package com.watervending.telemetry.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Depletion forecast, revenue, and offline recovery analytics for a vending machine")
public record DeviceAnalyticsDto(
        @Schema(description = "Unique device identifier", example = "vending-01")
        String deviceId,

        @Schema(description = "Average water consumption rate in liters per hour (excluding refill jumps)", example = "125.4")
        Double consumptionRateLitersPerHour,

        @Schema(description = "Average water level depletion rate in percent per hour (excluding refill jumps)", example = "25.08")
        Double consumptionRatePctPerHour,

        @Schema(description = "Estimated hours until empty tank (null when offline, locked, or insufficient data)", example = "3.4")
        Double estimatedHoursRemaining,

        @Schema(description = "Estimated revenue in UZS (litersSold * pricePerLiterUzs)", example = "62250")
        Long dailyRevenueUzs,

        @Schema(description = "Configured water price in UZS per liter", example = "500")
        Long pricePerLiterUzs,

        @Schema(description = "Total recovered offline Store-and-Forward telemetry records for this device", example = "4")
        Long bufferedRecordsCount,

        @Schema(description = "Number of recent telemetry samples analyzed (up to 15)", example = "15")
        Integer samplesAnalyzed,

        @Schema(description = "UTC timestamp when analytics were computed")
        Instant calculatedAt
) {
}
