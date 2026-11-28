package com.watervending.telemetry.dto;

import java.time.Instant;

public record CommandResponse(
        String commandId,
        String deviceId,
        String action,
        String status,
        Instant timestamp
) {
}
