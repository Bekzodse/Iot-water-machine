package com.watervending.telemetry.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(
        name = "alert_logs",
        indexes = {
                @Index(name = "idx_alert_logs_created_at", columnList = "created_at"),
                @Index(name = "idx_alert_logs_device_type_resolved", columnList = "device_id, type, resolved")
        }
)
public class AlertLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    @Column(name = "type", nullable = false, length = 32)
    private String type;

    @Column(name = "message", nullable = false, length = 512)
    private String message;

    @Column(name = "trigger_value")
    private Double triggerValue;

    @Column(name = "resolved", nullable = false)
    private Boolean resolved = false;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public AlertLog() {
    }

    public AlertLog(String deviceId, String type, String message, Double triggerValue, Instant createdAt) {
        this.deviceId = deviceId;
        this.type = type;
        this.message = message;
        this.triggerValue = triggerValue;
        this.resolved = false;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Double getTriggerValue() {
        return triggerValue;
    }

    public void setTriggerValue(Double triggerValue) {
        this.triggerValue = triggerValue;
    }

    public Boolean getResolved() {
        return resolved;
    }

    public void setResolved(Boolean resolved) {
        this.resolved = resolved;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
