package com.watervending.telemetry.dto;

import java.time.Instant;

public record StatusUpdateMessage(
        String deviceId,
        String status,
        Instant lastSeen
) {
}
