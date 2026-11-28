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
import java.util.regex.Pattern;

@Service
public class DeviceService {

    private static final Pattern DEVICE_ID_PATTERN = Pattern.compile("^[a-z0-9-]+$");
    private static final int MAX_COMMAND_MESSAGE_LENGTH = 512;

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
                .map(this::toDeviceDtoWithGeoDefaults)
                .toList();
    }

    @Transactional(readOnly = true)
    public DeviceDto getDevice(String deviceId) {
        String validId = validateDeviceId(deviceId);
        Device device = deviceRepository.findById(validId)
                .orElseThrow(() -> new DeviceNotFoundException(validId));
        return toDeviceDtoWithGeoDefaults(device);
    }

    @Transactional(readOnly = true)
    public DeviceAnalyticsDto getDeviceAnalytics(String deviceId) {
        String validId = validateDeviceId(deviceId);
        Device device = deviceRepository.findById(validId)
                .orElseThrow(() -> new DeviceNotFoundException(validId));
        return deviceAnalyticsService.computeForDevice(device);
    }

    @Transactional(readOnly = true)
    public List<TelemetryRecordDto> getRecentTelemetry(String deviceId, int limit) {
        String validId = validateDeviceId(deviceId);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<TelemetryRecord> latestDesc = new ArrayList<>(
                telemetryRecordRepository.findByDeviceIdOrderByTimestampDesc(validId, PageRequest.of(0, safeLimit))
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
        String validId = validateDeviceId(deviceId);
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return commandLogRepository.findByDeviceIdOrderByCreatedAtDesc(validId, PageRequest.of(0, safeLimit))
                .stream()
                .map(CommandAckDto::from)
                .toList();
    }

    public CommandResponse sendCommand(String deviceId, String rawAction) {
        String trimmedDeviceId = validateDeviceId(deviceId);
        if (!deviceRepository.existsById(trimmedDeviceId)) {
            throw new DeviceNotFoundException(trimmedDeviceId);
        }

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
            commandLog.setMessage(truncate(ex.getMessage(), MAX_COMMAND_MESSAGE_LENGTH));
            commandLog.setExecutedAt(Instant.now());
            commandLogRepository.save(commandLog);
            throw ex;
        }

        return new CommandResponse(commandId, trimmedDeviceId, action, CommandLog.STATUS_PENDING, now);
    }

    private String validateDeviceId(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId must not be blank");
        }
        String trimmed = deviceId.trim();
        if (!DEVICE_ID_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid deviceId '" + trimmed + "'. Must match ^[a-z0-9-]+$");
        }
        return trimmed;
    }

    private DeviceDto toDeviceDtoWithGeoDefaults(Device device) {
        DeviceAnalyticsDto analytics = deviceAnalyticsService.computeForDevice(device);
        Double lat = device.getLatitude();
        Double lng = device.getLongitude();
        String location = device.getLocation();
        if (lat == null || lng == null || location == null || location.isBlank()) {
            DeviceCatalog.GeoPreset preset = DeviceCatalog.forDevice(device.getDeviceId());
            if (lat == null) lat = preset.latitude();
            if (lng == null) lng = preset.longitude();
            if (location == null || location.isBlank()) location = preset.location();
        }
        return new DeviceDto(
                device.getDeviceId(),
                location,
                lat,
                lng,
                device.getStatus(),
                device.getWaterLevel(),
                device.getTds(),
                device.getTemperature(),
                device.getLitersSold(),
                device.getLocked(),
                Boolean.TRUE.equals(device.getSensorError()),
                false,
                device.getUptimeSec(),
                device.getLastSeen(),
                analytics.consumptionRateLitersPerHour(),
                analytics.estimatedHoursRemaining(),
                analytics.dailyRevenueUzs(),
                analytics.bufferedRecordsCount()
        );
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
