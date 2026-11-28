package com.watervending.telemetry.service;

import com.watervending.telemetry.dto.AlertPayload;
import com.watervending.telemetry.dto.DeviceDto;
import com.watervending.telemetry.dto.StatusUpdateMessage;
import com.watervending.telemetry.dto.TelemetryPayload;
import com.watervending.telemetry.entity.Device;
import com.watervending.telemetry.entity.TelemetryRecord;
import com.watervending.telemetry.repository.DeviceRepository;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class TelemetryProcessingService {

    private static final Logger log = LoggerFactory.getLogger(TelemetryProcessingService.class);

    private static final Map<String, String> DEFAULT_LOCATIONS = Map.of(
            "vending-01", "University Main Building",
            "vending-02", "Engineering Faculty Lobby",
            "vending-03", "Student Dormitory A"
    );

    private final DeviceRepository deviceRepository;
    private final TelemetryRecordRepository telemetryRecordRepository;
    private final AlertEvaluationService alertEvaluationService;
    private final SimpMessagingTemplate messagingTemplate;

    public TelemetryProcessingService(
            DeviceRepository deviceRepository,
            TelemetryRecordRepository telemetryRecordRepository,
            AlertEvaluationService alertEvaluationService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.deviceRepository = deviceRepository;
        this.telemetryRecordRepository = telemetryRecordRepository;
        this.alertEvaluationService = alertEvaluationService;
        this.messagingTemplate = messagingTemplate;
    }

    @Transactional
    public List<AlertPayload> processTelemetry(String topicDeviceId, TelemetryPayload payload) {
        String deviceId = (payload.deviceId() != null && !payload.deviceId().isBlank())
                ? payload.deviceId().trim()
                : topicDeviceId;
        Instant timestamp = payload.timestamp() != null ? payload.timestamp() : Instant.now();

        Device device = deviceRepository.findById(deviceId)
                .orElseGet(() -> createNewDevice(deviceId, "ONLINE"));

        // Receiving telemetry indicates the device is active
        if (device.getStatus() == null || device.getStatus().isBlank()) {
            device.setStatus("ONLINE");
        }
        device.setWaterLevel(payload.waterLevel());
        device.setTds(payload.tds());
        device.setTemperature(payload.temperature());
        device.setLitersSold(payload.litersSold());
        device.setLocked(Boolean.TRUE.equals(payload.locked()));
        device.setUptimeSec(payload.uptimeSec());
        device.setLastSeen(timestamp);
        deviceRepository.save(device);

        TelemetryRecord record = new TelemetryRecord(
                deviceId,
                payload.waterLevel() != null ? payload.waterLevel() : 0.0,
                payload.tds() != null ? payload.tds() : 0.0,
                payload.temperature() != null ? payload.temperature() : 0.0,
                payload.litersSold() != null ? payload.litersSold() : 0.0,
                timestamp
        );
        telemetryRecordRepository.save(record);

        DeviceDto dto = DeviceDto.from(device);
        messagingTemplate.convertAndSend("/topic/telemetry", dto);

        log.debug("Processed telemetry for {}: water={}%, tds={}ppm, temp={}C",
                deviceId, payload.waterLevel(), payload.tds(), payload.temperature());

        return alertEvaluationService.evaluateTelemetry(deviceId, payload, timestamp);
    }

    @Transactional
    public Optional<AlertPayload> processStatus(String deviceId, String rawStatus) {
        String normalizedStatus = rawStatus == null ? "" : rawStatus.trim().toUpperCase();
        if (!"ONLINE".equals(normalizedStatus) && !"OFFLINE".equals(normalizedStatus)) {
            log.warn("Ignoring unexpected status payload '{}' for {}", rawStatus, deviceId);
            return Optional.empty();
        }

        Instant now = Instant.now();
        Optional<Device> existing = deviceRepository.findById(deviceId);
        String previousStatus = existing.map(Device::getStatus).orElse(null);

        Device device = existing.orElseGet(() -> createNewDevice(deviceId, normalizedStatus));
        device.setStatus(normalizedStatus);
        device.setLastSeen(now);
        deviceRepository.save(device);

        StatusUpdateMessage statusMessage = new StatusUpdateMessage(deviceId, normalizedStatus, now);
        messagingTemplate.convertAndSend("/topic/status", statusMessage);

        log.info("Device {} status updated: {} -> {}", deviceId, previousStatus, normalizedStatus);

        return alertEvaluationService.evaluateStatusChange(deviceId, previousStatus, normalizedStatus, now);
    }

    private Device createNewDevice(String deviceId, String initialStatus) {
        Device device = new Device(deviceId, DEFAULT_LOCATIONS.getOrDefault(deviceId, "Campus Kiosk"));
        device.setStatus(initialStatus);
        return device;
    }
}
