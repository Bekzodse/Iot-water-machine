package com.watervending.telemetry.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(
        name = "command_logs",
        indexes = {
                @Index(name = "idx_command_logs_device_created", columnList = "device_id, created_at")
        }
)
public class CommandLog {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_EXECUTED = "EXECUTED";
    public static final String STATUS_FAILED = "FAILED";

    @Id
    @Column(name = "command_id", nullable = false, length = 64)
    private String commandId;

    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    @Column(name = "action", nullable = false, length = 32)
    private String action;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "message", length = 512)
    private String message;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "executed_at")
    private Instant executedAt;

    public CommandLog() {
    }

    public CommandLog(String commandId, String deviceId, String action, String status, Instant createdAt) {
        this.commandId = commandId;
        this.deviceId = deviceId;
        this.action = action;
        this.status = status;
        this.createdAt = createdAt;
    }

    public String getCommandId() {
        return commandId;
    }

    public void setCommandId(String commandId) {
        this.commandId = commandId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getExecutedAt() {
        return executedAt;
    }

    public void setExecutedAt(Instant executedAt) {
        this.executedAt = executedAt;
    }
}
