package com.watervending.telemetry.controller;

import com.watervending.telemetry.dto.AlertLogDto;
import com.watervending.telemetry.service.DeviceService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/alerts")
public class AlertController {

    private final DeviceService deviceService;

    public AlertController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    @GetMapping
    public ResponseEntity<List<AlertLogDto>> getAlerts(@RequestParam(defaultValue = "20") int limit) {
        return ResponseEntity.ok(deviceService.getRecentAlerts(limit));
    }
}
