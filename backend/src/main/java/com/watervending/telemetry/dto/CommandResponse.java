package com.watervending.telemetry.dto;

import java.time.Instant;

public record CommandResponse(
        String deviceId,
        String action,
        String status,
        Instant timestamp
) {
}
