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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class TelemetryProcessingService {

    private static final Logger log = LoggerFactory.getLogger(TelemetryProcessingService.class);
    private static final int MAX_ACK_MESSAGE_LENGTH = 512;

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
        if (payload == null) {
            log.warn("Ignoring null telemetry payload on topic for {}", topicDeviceId);
            return List.of();
        }

        // Enforce MQTT ACL topic isolation: topicDeviceId is authoritative
        if (payload.deviceId() != null && !payload.deviceId().isBlank()
                && !topicDeviceId.equals(payload.deviceId().trim())) {
            log.warn("Rejected telemetry with mismatched payload device_id='{}' on topic for '{}'",
                    payload.deviceId(), topicDeviceId);
            return List.of();
        }

        // Require core numeric sensor measurements to avoid persisting fabricated zeroes
        if (payload.waterLevel() == null || payload.tds() == null
                || payload.temperature() == null || payload.litersSold() == null) {
            log.warn("Ignoring incomplete telemetry payload for {} (missing required numeric fields)", topicDeviceId);
            return List.of();
        }

        String deviceId = topicDeviceId;
        double safeWaterLevel = clamp(payload.waterLevel(), 0.0, 100.0);
        double safeTds = Math.max(0.0, payload.tds());
        double safeTemperature = payload.temperature();
        double safeLitersSold = Math.max(0.0, payload.litersSold());
        Long safeUptimeSec = payload.uptimeSec() != null ? Math.max(0L, payload.uptimeSec()) : null;

        Instant timestamp = payload.timestamp() != null ? payload.timestamp() : Instant.now();
        boolean buffered = Boolean.TRUE.equals(payload.buffered());
        boolean tempOutOfRange = safeTemperature < AlertEvaluationService.MIN_VALID_TEMP_C
                || safeTemperature > AlertEvaluationService.MAX_VALID_TEMP_C;
        boolean sensorError = Boolean.TRUE.equals(payload.sensorError()) || tempOutOfRange;

        Device device = deviceRepository.findById(deviceId)
                .orElseGet(() -> createNewDevice(deviceId, "ONLINE"));

        applyGeolocation(device, payload.lat(), payload.lng());

        // Persist every telemetry record (including chronological buffered replays)
        TelemetryRecord record = new TelemetryRecord(
                deviceId,
                safeWaterLevel,
                safeTds,
                safeTemperature,
                safeLitersSold,
                timestamp,
                buffered,
                sensorError
        );
        telemetryRecordRepository.save(record);

        Instant previousLastSeen = device.getLastSeen();
        boolean isNewestBuffered = previousLastSeen == null || !timestamp.isBefore(previousLastSeen);
        // Live telemetry always updates current snapshot; buffered replay only updates if not older than live state
        boolean shouldUpdateDeviceState = !buffered || device.getWaterLevel() == null || isNewestBuffered;

        boolean recoveredFromOffline = false;
        if (shouldUpdateDeviceState) {
            if (!buffered && !"ONLINE".equalsIgnoreCase(device.getStatus())) {
                device.setStatus("ONLINE");
                recoveredFromOffline = true;
            } else if (device.getStatus() == null || device.getStatus().isBlank()) {
                device.setStatus("ONLINE");
            }
            device.setWaterLevel(safeWaterLevel);
            device.setTds(safeTds);
            device.setTemperature(safeTemperature);
            device.setLitersSold(safeLitersSold);
            device.setLocked(Boolean.TRUE.equals(payload.locked()));
            device.setSensorError(sensorError);
            device.setUptimeSec(safeUptimeSec);
            if (!buffered || previousLastSeen == null || timestamp.isAfter(previousLastSeen)) {
                device.setLastSeen(timestamp);
            }
            deviceRepository.save(device);
        }

        if (recoveredFromOffline) {
            alertEvaluationService.evaluateStatusChange(deviceId, "OFFLINE", "ONLINE", timestamp);
            StatusUpdateMessage recoveredStatus = new StatusUpdateMessage(deviceId, "ONLINE", timestamp);
            sendAfterCommit("/topic/status", recoveredStatus);
        }

        DeviceAnalyticsDto analytics = deviceAnalyticsService.computeForDevice(device);
        DeviceDto dto = new DeviceDto(
                device.getDeviceId(),
                device.getLocation(),
                device.getLatitude(),
                device.getLongitude(),
                device.getStatus(),
                buffered ? safeWaterLevel : device.getWaterLevel(),
                buffered ? safeTds : device.getTds(),
                buffered ? safeTemperature : device.getTemperature(),
                buffered ? safeLitersSold : device.getLitersSold(),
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
        sendAfterCommit("/topic/telemetry", dto);

        if (buffered) {
            log.info("Processed BUFFERED telemetry for {} [{}]: water={}%, tds={}ppm, temp={}C",
                    deviceId, timestamp, safeWaterLevel, safeTds, safeTemperature);
            // Avoid letting stale historical replays corrupt live alert cooldowns or prematurely resolve active alerts
            if (!isNewestBuffered) {
                return List.of();
            }
        } else {
            log.debug("Processed telemetry for {}: water={}%, tds={}ppm, temp={}C, sensorError={}",
                    deviceId, safeWaterLevel, safeTds, safeTemperature, sensorError);
        }

        TelemetryPayload sanitizedPayload = new TelemetryPayload(
                deviceId,
                safeWaterLevel,
                safeTds,
                safeTemperature,
                safeLitersSold,
                Boolean.TRUE.equals(payload.locked()),
                safeUptimeSec,
                timestamp,
                sensorError,
                buffered,
                payload.lat(),
                payload.lng()
        );
        return alertEvaluationService.evaluateTelemetry(deviceId, sanitizedPayload, timestamp);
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
        // Only initialize lastSeen if absent (preserve device telemetry clock precision)
        if (device.getLastSeen() == null) {
            device.setLastSeen(now);
        }
        deviceRepository.save(device);

        StatusUpdateMessage statusMessage = new StatusUpdateMessage(deviceId, normalizedStatus, now);
        sendAfterCommit("/topic/status", statusMessage);

        log.info("Device {} status updated: {} -> {}", deviceId, previousStatus, normalizedStatus);

        return alertEvaluationService.evaluateStatusChange(deviceId, previousStatus, normalizedStatus, now);
    }

    @Transactional
    public CommandAckDto processCommandAck(String topicDeviceId, CommandAckPayload ack) {
        if (ack == null) {
            return null;
        }
        // Enforce MQTT ACL topic isolation: payload device_id cannot spoof another device
        if (ack.deviceId() != null && !ack.deviceId().isBlank()
                && !topicDeviceId.equals(ack.deviceId().trim())) {
            log.warn("Rejected ACK with mismatched payload device_id='{}' on topic for '{}'",
                    ack.deviceId(), topicDeviceId);
            return null;
        }

        String commandId = (ack.commandId() != null && !ack.commandId().isBlank())
                ? ack.commandId().trim()
                : UUID.randomUUID().toString();
        String deviceId = topicDeviceId;
        String action = (ack.action() != null && !ack.action().isBlank())
                ? ack.action().trim().toUpperCase(Locale.ROOT)
                : "UNKNOWN";
        String normalizedStatus = normalizeAckStatus(ack.status());
        Instant executedAt = ack.timestamp() != null ? ack.timestamp() : Instant.now();
        String safeMessage = truncate(ack.message(), MAX_ACK_MESSAGE_LENGTH);

        Optional<CommandLog> existingOpt = commandLogRepository.findById(commandId);
        if (existingOpt.isPresent()) {
            CommandLog existing = existingOpt.get();
            if (!deviceId.equals(existing.getDeviceId())) {
                log.warn("Rejected ACK for commandId={} belonging to '{}' from topic device '{}'",
                        commandId, existing.getDeviceId(), deviceId);
                return null;
            }
            // Idempotent QoS 1 redelivery guard: skip duplicate broadcast for already-terminal ACK
            if (normalizedStatus.equalsIgnoreCase(existing.getStatus())
                    && (CommandLog.STATUS_EXECUTED.equals(existing.getStatus())
                    || CommandLog.STATUS_FAILED.equals(existing.getStatus()))) {
                log.debug("Ignoring duplicate terminal ACK for commandId={} ({})", commandId, normalizedStatus);
                return CommandAckDto.from(existing);
            }
        }

        CommandLog commandLog = existingOpt
                .orElseGet(() -> new CommandLog(commandId, deviceId, action, normalizedStatus, executedAt));

        commandLog.setStatus(normalizedStatus);
        commandLog.setMessage(safeMessage);
        commandLog.setExecutedAt(executedAt);
        CommandLog saved = commandLogRepository.save(commandLog);

        CommandAckDto dto = CommandAckDto.from(saved);
        sendAfterCommit("/topic/acks", dto);

        log.info("Processed command ACK: commandId={}, deviceId={}, action={}, status={} ({})",
                commandId, deviceId, saved.getAction(), normalizedStatus, safeMessage);

        return dto;
    }

    private void sendAfterCommit(String destination, Object payload) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    messagingTemplate.convertAndSend(destination, payload);
                }
            });
        } else {
            messagingTemplate.convertAndSend(destination, payload);
        }
    }

    private String normalizeAckStatus(String rawStatus) {
        if (rawStatus != null && CommandLog.STATUS_EXECUTED.equalsIgnoreCase(rawStatus.trim())) {
            return CommandLog.STATUS_EXECUTED;
        }
        return CommandLog.STATUS_FAILED;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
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
