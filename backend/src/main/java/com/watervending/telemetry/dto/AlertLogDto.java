package com.watervending.telemetry.dto;

import com.watervending.telemetry.entity.AlertLog;

import java.time.Instant;

public record AlertLogDto(
        Long id,
        String deviceId,
        String type,
        String message,
        Double value,
        Boolean resolved,
        Instant createdAt
) {
    public static AlertLogDto from(AlertLog alert) {
        return new AlertLogDto(
                alert.getId(),
                alert.getDeviceId(),
                alert.getType(),
                alert.getMessage(),
                alert.getTriggerValue(),
                alert.getResolved(),
                alert.getCreatedAt()
        );
    }
}
