package com.watervending.telemetry.dto;

import com.watervending.telemetry.entity.CommandLog;

import java.time.Instant;

/**
 * Outbound DTO for WebSocket {@code /topic/acks} and REST command logs.
 */
public record CommandAckDto(
        String commandId,
        String deviceId,
        String action,
        String status,
        String message,
        Instant createdAt,
        Instant executedAt
) {
    public static CommandAckDto from(CommandLog log) {
        return new CommandAckDto(
                log.getCommandId(),
                log.getDeviceId(),
                log.getAction(),
                log.getStatus(),
                log.getMessage(),
                log.getCreatedAt(),
                log.getExecutedAt()
        );
    }
}
