package com.watervending.telemetry.dto;

import com.watervending.telemetry.entity.TelemetryRecord;

import java.time.Instant;

public record TelemetryRecordDto(
        Long id,
        String deviceId,
        Double waterLevel,
        Double tds,
        Double temperature,
        Double litersSold,
        Instant timestamp
) {
    public static TelemetryRecordDto from(TelemetryRecord record) {
        return new TelemetryRecordDto(
                record.getId(),
                record.getDeviceId(),
                record.getWaterLevel(),
                record.getTds(),
                record.getTemperature(),
                record.getLitersSold(),
                record.getTimestamp()
        );
    }
}
