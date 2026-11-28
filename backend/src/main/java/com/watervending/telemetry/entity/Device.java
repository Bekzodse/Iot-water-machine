package com.watervending.telemetry.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "devices")
public class Device {

    @Id
    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    @Column(name = "location", length = 128)
    private String location;

    @Column(name = "latitude")
    private Double latitude;

    @Column(name = "longitude")
    private Double longitude;

    @Column(name = "status", nullable = false, length = 16)
    private String status = "OFFLINE";

    @Column(name = "water_level")
    private Double waterLevel;

    @Column(name = "tds")
    private Double tds;

    @Column(name = "temperature")
    private Double temperature;

    @Column(name = "liters_sold")
    private Double litersSold;

    @Column(name = "locked", nullable = false)
    private Boolean locked = false;

    @Column(name = "sensor_error")
    private Boolean sensorError = false;

    @Column(name = "uptime_sec")
    private Long uptimeSec;

    @Column(name = "last_seen")
    private Instant lastSeen;

    public Device() {
    }

    public Device(String deviceId, String location) {
        this.deviceId = deviceId;
        this.location = location;
        this.status = "OFFLINE";
        this.locked = false;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public Double getLatitude() {
        return latitude;
    }

    public void setLatitude(Double latitude) {
        this.latitude = latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public void setLongitude(Double longitude) {
        this.longitude = longitude;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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

    public Boolean getLocked() {
        return locked;
    }

    public void setLocked(Boolean locked) {
        this.locked = locked;
    }

    public Boolean getSensorError() {
        return sensorError;
    }

    public void setSensorError(Boolean sensorError) {
        this.sensorError = sensorError;
    }

    public Long getUptimeSec() {
        return uptimeSec;
    }

    public void setUptimeSec(Long uptimeSec) {
        this.uptimeSec = uptimeSec;
    }

    public Instant getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(Instant lastSeen) {
        this.lastSeen = lastSeen;
    }
}
