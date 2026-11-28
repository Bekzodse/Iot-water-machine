package com.watervending.telemetry.dto;

import com.watervending.telemetry.entity.Device;

import java.time.Instant;

public record DeviceDto(
        String deviceId,
        String location,
        String status,
        Double waterLevel,
        Double tds,
        Double temperature,
        Double litersSold,
        Boolean locked,
        Long uptimeSec,
        Instant lastSeen
) {
    public static DeviceDto from(Device device) {
        return new DeviceDto(
                device.getDeviceId(),
                device.getLocation(),
                device.getStatus(),
                device.getWaterLevel(),
                device.getTds(),
                device.getTemperature(),
                device.getLitersSold(),
                device.getLocked(),
                device.getUptimeSec(),
                device.getLastSeen()
        );
    }
}
