package com.watervending.telemetry.controller;

import com.watervending.telemetry.dto.CommandAckDto;
import com.watervending.telemetry.dto.CommandRequest;
import com.watervending.telemetry.dto.CommandResponse;
import com.watervending.telemetry.dto.DeviceDto;
import com.watervending.telemetry.dto.TelemetryRecordDto;
import com.watervending.telemetry.service.DeviceService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/devices")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @GetMapping
    public ResponseEntity<List<DeviceDto>> getDevices() {
        return ResponseEntity.ok(deviceService.listDevices());
    }

    @GetMapping("/{deviceId}/telemetry")
    public ResponseEntity<List<TelemetryRecordDto>> getDeviceTelemetry(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "30") int limit
    ) {
        return ResponseEntity.ok(deviceService.getRecentTelemetry(deviceId, limit));
    }

    @GetMapping("/{deviceId}/commands")
    public ResponseEntity<List<CommandAckDto>> getDeviceCommands(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok(deviceService.getRecentCommands(deviceId, limit));
    }

    @PostMapping("/{deviceId}/command")
    public ResponseEntity<CommandResponse> sendCommand(
            @PathVariable String deviceId,
            @Valid @RequestBody CommandRequest request
    ) {
        return ResponseEntity.ok(deviceService.sendCommand(deviceId, request.action()));
    }
}
