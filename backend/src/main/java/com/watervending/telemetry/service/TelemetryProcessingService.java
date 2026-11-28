package com.watervending.telemetry.service;

import com.watervending.telemetry.config.DeviceCatalog;
import com.watervending.telemetry.dto.AlertPayload;
import com.watervending.telemetry.dto.CommandAckDto;
import com.watervending.telemetry.dto.CommandAckPayload;
import com.watervending.telemetry.dto.DeviceAnalyticsDto;
import com.watervending.telemetry.dto.DeviceDto;
import com.watervending.telemetry.dto.StatusUpdateMessage;
import com.watervending.telemetry.dto.TelemetryPayload;
import com.watervending.telemetry.entity.CommandLog;
import com.watervending.telemetry.entity.Device;
import com.watervending.telemetry.entity.TelemetryRecord;
import com.watervending.telemetry.repository.CommandLogRepository;
import com.watervending.telemetry.repository.DeviceRepository;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class TelemetryProcessingService {

    private static final Logger log = LoggerFactory.getLogger(TelemetryProcessingService.class);

    private final DeviceRepository deviceRepository;
    private final TelemetryRecordRepository telemetryRecordRepository;
    private final CommandLogRepository commandLogRepository;
    private final AlertEvaluationService alertEvaluationService;
    private final DeviceAnalyticsService deviceAnalyticsService;
    private final SimpMessagingTemplate messagingTemplate;

    public TelemetryProcessingService(
            DeviceRepository deviceRepository,
            TelemetryRecordRepository telemetryRecordRepository,
            CommandLogRepository commandLogRepository,
            AlertEvaluationService alertEvaluationService,
            DeviceAnalyticsService deviceAnalyticsService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.deviceRepository = deviceRepository;
        this.telemetryRecordRepository = telemetryRecordRepository;
        this.commandLogRepository = commandLogRepository;
        this.alertEvaluationService = alertEvaluationService;
        this.deviceAnalyticsService = deviceAnalyticsService;
        this.messagingTemplate = messagingTemplate;
    }

    @Transactional
    public List<AlertPayload> processTelemetry(String topicDeviceId, TelemetryPayload payload) {
        String deviceId = (payload.deviceId() != null && !payload.deviceId().isBlank())
                ? payload.deviceId().trim()
                : topicDeviceId;
        Instant timestamp = payload.timestamp() != null ? payload.timestamp() : Instant.now();
        boolean buffered = Boolean.TRUE.equals(payload.buffered());
        boolean tempOutOfRange = payload.temperature() != null
                && (payload.temperature() < AlertEvaluationService.MIN_VALID_TEMP_C
                || payload.temperature() > AlertEvaluationService.MAX_VALID_TEMP_C);
        boolean sensorError = Boolean.TRUE.equals(payload.sensorError()) || tempOutOfRange;

        Device device = deviceRepository.findById(deviceId)
                .orElseGet(() -> createNewDevice(deviceId, "ONLINE"));

        // Ensure geolocation is populated (telemetry lat/lng overrides preset when provided)
        applyGeolocation(device, payload.lat(), payload.lng());

        // Persist every telemetry record (including chronological buffered replays)
        TelemetryRecord record = new TelemetryRecord(
                deviceId,
                payload.waterLevel() != null ? payload.waterLevel() : 0.0,
                payload.tds() != null ? payload.tds() : 0.0,
                payload.temperature() != null ? payload.temperature() : 0.0,
                payload.litersSold() != null ? payload.litersSold() : 0.0,
                timestamp,
                buffered,
                sensorError
        );
        telemetryRecordRepository.save(record);

        // Update current device snapshot unless an even newer live telemetry packet already updated it
        boolean shouldUpdateDeviceState = device.getWaterLevel() == null
                || device.getLastSeen() == null
                || !timestamp.isBefore(device.getLastSeen())
                || buffered;
        if (shouldUpdateDeviceState) {
            if (device.getStatus() == null || device.getStatus().isBlank()) {
                device.setStatus("ONLINE");
            }
            device.setWaterLevel(payload.waterLevel());
            device.setTds(payload.tds());
            device.setTemperature(payload.temperature());
            device.setLitersSold(payload.litersSold());
            device.setLocked(Boolean.TRUE.equals(payload.locked()));
            device.setSensorError(sensorError);
            device.setUptimeSec(payload.uptimeSec());
            // Keep historical timestamp for chronological buffered chart points, never regress live lastSeen
            if (!buffered || device.getLastSeen() == null || timestamp.isAfter(device.getLastSeen())) {
                device.setLastSeen(timestamp);
            }
            deviceRepository.save(device);
        }

        DeviceAnalyticsDto analytics = deviceAnalyticsService.computeForDevice(device);
        // Broadcast exact record timestamp on buffered replays so charts plot historical time accurately
        DeviceDto dto = new DeviceDto(
                device.getDeviceId(),
                device.getLocation(),
                device.getLatitude(),
                device.getLongitude(),
                device.getStatus(),
                buffered ? payload.waterLevel() : device.getWaterLevel(),
                buffered ? payload.tds() : device.getTds(),
                buffered ? payload.temperature() : device.getTemperature(),
                buffered ? payload.litersSold() : device.getLitersSold(),
                device.getLocked(),
                buffered ? sensorError : Boolean.TRUE.equals(device.getSensorError()),
                buffered,
                device.getUptimeSec(),
                buffered ? timestamp : device.getLastSeen(),
                analytics.consumptionRateLitersPerHour(),
                analytics.estimatedHoursRemaining(),
                analytics.dailyRevenueUzs(),
                analytics.bufferedRecordsCount()
        );
        messagingTemplate.convertAndSend("/topic/telemetry", dto);

        if (buffered) {
            log.info("Processed BUFFERED telemetry for {} [{}]: water={}%, tds={}ppm, temp={}C",
                    deviceId, timestamp, payload.waterLevel(), payload.tds(), payload.temperature());
        } else {
            log.debug("Processed telemetry for {}: water={}%, tds={}ppm, temp={}C, sensorError={}",
                    deviceId, payload.waterLevel(), payload.tds(), payload.temperature(), sensorError);
        }

        return alertEvaluationService.evaluateTelemetry(deviceId, payload, timestamp);
    }

    @Transactional
    public Optional<AlertPayload> processStatus(String deviceId, String rawStatus) {
        String normalizedStatus = rawStatus == null ? "" : rawStatus.trim().toUpperCase(Locale.ROOT);
        if (!"ONLINE".equals(normalizedStatus) && !"OFFLINE".equals(normalizedStatus)) {
            log.warn("Ignoring unexpected status payload '{}' for {}", rawStatus, deviceId);
            return Optional.empty();
        }

        Instant now = Instant.now();
        Optional<Device> existing = deviceRepository.findById(deviceId);
        String previousStatus = existing.map(Device::getStatus).orElse(null);

        Device device = existing.orElseGet(() -> createNewDevice(deviceId, normalizedStatus));
        applyGeolocation(device, null, null);
        device.setStatus(normalizedStatus);
        device.setLastSeen(now);
        deviceRepository.save(device);

        StatusUpdateMessage statusMessage = new StatusUpdateMessage(deviceId, normalizedStatus, now);
        messagingTemplate.convertAndSend("/topic/status", statusMessage);

        log.info("Device {} status updated: {} -> {}", deviceId, previousStatus, normalizedStatus);

        return alertEvaluationService.evaluateStatusChange(deviceId, previousStatus, normalizedStatus, now);
    }

    @Transactional
    public CommandAckDto processCommandAck(String topicDeviceId, CommandAckPayload ack) {
        String commandId = (ack.commandId() != null && !ack.commandId().isBlank())
                ? ack.commandId().trim()
                : UUID.randomUUID().toString();
        String deviceId = (ack.deviceId() != null && !ack.deviceId().isBlank())
                ? ack.deviceId().trim()
                : topicDeviceId;
        String action = (ack.action() != null && !ack.action().isBlank())
                ? ack.action().trim().toUpperCase(Locale.ROOT)
                : "UNKNOWN";
        String normalizedStatus = normalizeAckStatus(ack.status());
        Instant executedAt = ack.timestamp() != null ? ack.timestamp() : Instant.now();

        CommandLog commandLog = commandLogRepository.findById(commandId)
                .orElseGet(() -> new CommandLog(commandId, deviceId, action, normalizedStatus, executedAt));

        commandLog.setStatus(normalizedStatus);
        commandLog.setMessage(ack.message());
        commandLog.setExecutedAt(executedAt);
        CommandLog saved = commandLogRepository.save(commandLog);

        CommandAckDto dto = CommandAckDto.from(saved);
        messagingTemplate.convertAndSend("/topic/acks", dto);

        log.info("Processed command ACK: commandId={}, deviceId={}, action={}, status={} ({})",
                commandId, deviceId, saved.getAction(), normalizedStatus, ack.message());

        return dto;
    }

    private String normalizeAckStatus(String rawStatus) {
        if (rawStatus != null && CommandLog.STATUS_EXECUTED.equalsIgnoreCase(rawStatus.trim())) {
            return CommandLog.STATUS_EXECUTED;
        }
        return CommandLog.STATUS_FAILED;
    }

    private Device createNewDevice(String deviceId, String initialStatus) {
        DeviceCatalog.GeoPreset preset = DeviceCatalog.forDevice(deviceId);
        Device device = new Device(deviceId, preset.location());
        device.setLatitude(preset.latitude());
        device.setLongitude(preset.longitude());
        device.setStatus(initialStatus);
        return device;
    }

    private void applyGeolocation(Device device, Double incomingLat, Double incomingLng) {
        DeviceCatalog.GeoPreset preset = DeviceCatalog.forDevice(device.getDeviceId());
        if (incomingLat != null && incomingLng != null) {
            device.setLatitude(incomingLat);
            device.setLongitude(incomingLng);
        } else {
            if (device.getLatitude() == null) {
                device.setLatitude(preset.latitude());
            }
            if (device.getLongitude() == null) {
                device.setLongitude(preset.longitude());
            }
        }
        if (device.getLocation() == null || device.getLocation().isBlank()) {
            device.setLocation(preset.location());
        }
    }
}
