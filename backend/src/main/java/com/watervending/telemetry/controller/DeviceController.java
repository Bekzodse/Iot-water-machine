package com.watervending.telemetry.controller;

import com.watervending.telemetry.dto.CommandAckDto;
import com.watervending.telemetry.dto.CommandRequest;
import com.watervending.telemetry.dto.CommandResponse;
import com.watervending.telemetry.dto.DeviceAnalyticsDto;
import com.watervending.telemetry.dto.DeviceDto;
import com.watervending.telemetry.dto.TelemetryRecordDto;
import com.watervending.telemetry.service.DeviceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Devices", description = "Water vending machine telemetry, analytics, geolocation, and closed-loop command control")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @GetMapping
    @Operation(
            summary = "List all vending machines",
            description = "Returns the current live state, Tashkent geolocation coordinates, depletion forecast, daily revenue (UZS), and buffered recovery counts for every registered vending machine."
    )
    public ResponseEntity<List<DeviceDto>> getDevices() {
        return ResponseEntity.ok(deviceService.listDevices());
    }

    @GetMapping("/{deviceId}")
    @Operation(
            summary = "Get a single vending machine snapshot",
            description = "Returns live telemetry, Tashkent geolocation, depletion forecast, and daily revenue for a specific vending machine."
    )
    public ResponseEntity<DeviceDto> getDevice(
            @Parameter(description = "Unique kiosk identifier", example = "vending-01")
            @PathVariable String deviceId
    ) {
        return ResponseEntity.ok(deviceService.getDevice(deviceId));
    }

    @GetMapping("/{deviceId}/telemetry")
    @Operation(
            summary = "Get recent telemetry history",
            description = "Returns recent telemetry samples for a device in chronological order (oldest to newest) for live charting."
    )
    public ResponseEntity<List<TelemetryRecordDto>> getDeviceTelemetry(
            @Parameter(description = "Unique kiosk identifier", example = "vending-01")
            @PathVariable String deviceId,
            @Parameter(description = "Maximum number of recent records to return (1-500)", example = "30")
            @RequestParam(defaultValue = "30") int limit
    ) {
        return ResponseEntity.ok(deviceService.getRecentTelemetry(deviceId, limit));
    }

    @GetMapping("/{deviceId}/analytics")
    @Operation(
            summary = "Get depletion forecast & revenue analytics",
            description = "Calculates consumption rate (L/h and %/h) from the last 15 readings (ignoring refill jumps), estimates remaining hours until empty, computes daily revenue in UZS, and reports recovered offline buffered records."
    )
    public ResponseEntity<DeviceAnalyticsDto> getDeviceAnalytics(
            @Parameter(description = "Unique kiosk identifier", example = "vending-01")
            @PathVariable String deviceId
    ) {
        return ResponseEntity.ok(deviceService.getDeviceAnalytics(deviceId));
    }

    @GetMapping("/{deviceId}/commands")
    @Operation(
            summary = "Get recent command ACK history",
            description = "Returns recent closed-loop remote commands dispatched to this machine along with their PENDING / EXECUTED / FAILED status."
    )
    public ResponseEntity<List<CommandAckDto>> getDeviceCommands(
            @Parameter(description = "Unique kiosk identifier", example = "vending-01")
            @PathVariable String deviceId,
            @Parameter(description = "Maximum number of command logs to return (1-200)", example = "10")
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ResponseEntity.ok(deviceService.getRecentCommands(deviceId, limit));
    }

    @PostMapping("/{deviceId}/command")
    @Operation(
            summary = "Send a remote command via MQTT",
            description = "Generates a UUID command_id, persists a PENDING CommandLog, publishes the command to vending/{deviceId}/command (QoS 1), and returns immediately. Execution confirmation arrives asynchronously on /topic/acks."
    )
    public ResponseEntity<CommandResponse> sendCommand(
            @Parameter(description = "Unique kiosk identifier", example = "vending-01")
            @PathVariable String deviceId,
            @Valid @RequestBody CommandRequest request
    ) {
        return ResponseEntity.ok(deviceService.sendCommand(deviceId, request.action()));
    }
}
