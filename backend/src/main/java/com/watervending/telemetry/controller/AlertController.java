package com.watervending.telemetry.controller;

import com.watervending.telemetry.dto.AlertLogDto;
import com.watervending.telemetry.service.DeviceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/alerts")
@Tag(name = "Alerts", description = "Real-time threshold, outage, and sensor fault alert logs")
public class AlertController {

    private final DeviceService deviceService;

    public AlertController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @GetMapping
    @Operation(
            summary = "List recent alert logs",
            description = "Returns recent fleet alerts (LOW_WATER, DEVICE_OFFLINE, HIGH_TDS, SENSOR_FAULT) ordered newest first."
    )
    public ResponseEntity<List<AlertLogDto>> getAlerts(
            @Parameter(description = "Maximum number of alerts to return (1-200)", example = "20")
            @RequestParam(defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok(deviceService.getRecentAlerts(limit));
    }
}
