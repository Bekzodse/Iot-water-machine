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
        name = "telemetry_records",
        indexes = {
                @Index(name = "idx_telemetry_device_timestamp", columnList = "device_id, timestamp")
        }
)
public class TelemetryRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    @Column(name = "water_level", nullable = false)
    private Double waterLevel;

    @Column(name = "tds", nullable = false)
    private Double tds;

    @Column(name = "temperature", nullable = false)
    private Double temperature;

    @Column(name = "liters_sold", nullable = false)
    private Double litersSold;

    @Column(name = "timestamp", nullable = false)
    private Instant timestamp;

    @Column(name = "buffered")
    private Boolean buffered = false;

    @Column(name = "sensor_error")
    private Boolean sensorError = false;

    public TelemetryRecord() {
    }

    public TelemetryRecord(
            String deviceId,
            Double waterLevel,
            Double tds,
            Double temperature,
            Double litersSold,
            Instant timestamp
    ) {
        this(deviceId, waterLevel, tds, temperature, litersSold, timestamp, false, false);
    }

    public TelemetryRecord(
            String deviceId,
            Double waterLevel,
            Double tds,
            Double temperature,
            Double litersSold,
            Instant timestamp,
            Boolean buffered,
            Boolean sensorError
    ) {
        this.deviceId = deviceId;
        this.waterLevel = waterLevel;
        this.tds = tds;
        this.temperature = temperature;
        this.litersSold = litersSold;
        this.timestamp = timestamp;
        this.buffered = Boolean.TRUE.equals(buffered);
        this.sensorError = Boolean.TRUE.equals(sensorError);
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

    public Double getWaterLevel() {
        return waterLevel;
    }

    public void setWaterLevel(Double waterLevel) {
        this.waterLevel = waterLevel;
    }

    public Double getTds() {
        return tds;
    }

    public void setTds(Double tds) {
        this.tds = tds;
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setTemperature(Double temperature) {
        this.temperature = temperature;
    }

    public Double getLitersSold() {
        return litersSold;
    }

    public void setLitersSold(Double litersSold) {
        this.litersSold = litersSold;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Instant timestamp) {
        this.timestamp = timestamp;
    }

    public Boolean getBuffered() {
        return buffered;
    }

    public void setBuffered(Boolean buffered) {
        this.buffered = buffered;
    }

    public Boolean getSensorError() {
        return sensorError;
    }

    public void setSensorError(Boolean sensorError) {
        this.sensorError = sensorError;
    }
}
