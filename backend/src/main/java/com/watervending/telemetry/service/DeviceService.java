package com.watervending.telemetry.service;

import com.watervending.telemetry.config.DeviceCatalog;
import com.watervending.telemetry.dto.AlertLogDto;
import com.watervending.telemetry.dto.CommandAckDto;
import com.watervending.telemetry.dto.CommandResponse;
import com.watervending.telemetry.dto.DeviceAnalyticsDto;
import com.watervending.telemetry.dto.DeviceDto;
import com.watervending.telemetry.dto.TelemetryRecordDto;
import com.watervending.telemetry.entity.CommandLog;
import com.watervending.telemetry.entity.Device;
import com.watervending.telemetry.entity.TelemetryRecord;
import com.watervending.telemetry.repository.AlertLogRepository;
import com.watervending.telemetry.repository.CommandLogRepository;
import com.watervending.telemetry.repository.DeviceRepository;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class DeviceService {

    private static final Set<String> ALLOWED_ACTIONS = Set.of(
            "LOCK",
            "UNLOCK",
            "REBOOT",
            "REFILL",
            "SIMULATE_TDS_SPIKE",
            "SIMULATE_SENSOR_FAULT",
            "SIMULATE_DROP"
    );

    private final DeviceRepository deviceRepository;
    private final TelemetryRecordRepository telemetryRecordRepository;
    private final AlertLogRepository alertLogRepository;
    private final CommandLogRepository commandLogRepository;
    private final DeviceAnalyticsService deviceAnalyticsService;
    private final MqttGatewayService mqttGatewayService;

    public DeviceService(
            DeviceRepository deviceRepository,
            TelemetryRecordRepository telemetryRecordRepository,
            AlertLogRepository alertLogRepository,
            CommandLogRepository commandLogRepository,
            DeviceAnalyticsService deviceAnalyticsService,
            MqttGatewayService mqttGatewayService
    ) {
        this.deviceRepository = deviceRepository;
        this.telemetryRecordRepository = telemetryRecordRepository;
        this.alertLogRepository = alertLogRepository;
        this.commandLogRepository = commandLogRepository;
        this.deviceAnalyticsService = deviceAnalyticsService;
        this.mqttGatewayService = mqttGatewayService;
    }

    @Transactional(readOnly = true)
    public List<DeviceDto> listDevices() {
        return deviceRepository.findAllByOrderByDeviceIdAsc()
                .stream()
                .map(device -> {
                    ensureGeoDefaultsInView(device);
                    DeviceAnalyticsDto analytics = deviceAnalyticsService.computeForDevice(device);
                    return DeviceDto.from(device, false, analytics);
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public DeviceAnalyticsDto getDeviceAnalytics(String deviceId) {
        Device device = deviceRepository.findById(deviceId)
                .orElseThrow(() -> new DeviceNotFoundException(deviceId));
        return deviceAnalyticsService.computeForDevice(device);
    }

    @Transactional(readOnly = true)
    public List<TelemetryRecordDto> getRecentTelemetry(String deviceId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<TelemetryRecord> latestDesc = new ArrayList<>(
                telemetryRecordRepository.findByDeviceIdOrderByTimestampDesc(deviceId, PageRequest.of(0, safeLimit))
        );
        // Return chronologically ascending so frontend charts render left-to-right
        Collections.reverse(latestDesc);
        return latestDesc.stream()
                .map(TelemetryRecordDto::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AlertLogDto> getRecentAlerts(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return alertLogRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, safeLimit))
                .stream()
                .map(AlertLogDto::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<CommandAckDto> getRecentCommands(String deviceId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return commandLogRepository.findByDeviceIdOrderByCreatedAtDesc(deviceId, PageRequest.of(0, safeLimit))
                .stream()
                .map(CommandAckDto::from)
                .toList();
    }

    public CommandResponse sendCommand(String deviceId, String rawAction) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId must not be blank");
        }
        String trimmedDeviceId = deviceId.trim();
        String action = rawAction == null ? "" : rawAction.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException(
                    "Unsupported action '" + rawAction + "'. Allowed actions: " + String.join(", ", ALLOWED_ACTIONS)
            );
        }

        String commandId = UUID.randomUUID().toString();
        Instant now = Instant.now();

        CommandLog commandLog = new CommandLog(
                commandId,
                trimmedDeviceId,
                action,
                CommandLog.STATUS_PENDING,
                now
        );
        commandLogRepository.save(commandLog);

        try {
            mqttGatewayService.publishCommand(commandId, trimmedDeviceId, action, now);
        } catch (RuntimeException ex) {
            commandLog.setStatus(CommandLog.STATUS_FAILED);
            commandLog.setMessage(ex.getMessage());
            commandLog.setExecutedAt(Instant.now());
            commandLogRepository.save(commandLog);
            throw ex;
        }

        return new CommandResponse(commandId, trimmedDeviceId, action, CommandLog.STATUS_PENDING, now);
    }

    private void ensureGeoDefaultsInView(Device device) {
        if (device.getLatitude() == null || device.getLongitude() == null) {
            DeviceCatalog.GeoPreset preset = DeviceCatalog.forDevice(device.getDeviceId());
            if (device.getLatitude() == null) {
                device.setLatitude(preset.latitude());
            }
            if (device.getLongitude() == null) {
                device.setLongitude(preset.longitude());
            }
        }
    }
}
