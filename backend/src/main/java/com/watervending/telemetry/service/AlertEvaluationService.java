package com.watervending.telemetry.service;

import com.watervending.telemetry.config.AlertProperties;
import com.watervending.telemetry.dto.AlertLogDto;
import com.watervending.telemetry.dto.AlertPayload;
import com.watervending.telemetry.dto.TelemetryPayload;
import com.watervending.telemetry.entity.AlertLog;
import com.watervending.telemetry.repository.AlertLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AlertEvaluationService {

    public static final String TYPE_LOW_WATER = "LOW_WATER";
    public static final String TYPE_DEVICE_OFFLINE = "DEVICE_OFFLINE";
    public static final String TYPE_HIGH_TDS = "HIGH_TDS";
    public static final String TYPE_SENSOR_FAULT = "SENSOR_FAULT";

    public static final double MIN_VALID_TEMP_C = -10.0;
    public static final double MAX_VALID_TEMP_C = 60.0;

    private static final Logger log = LoggerFactory.getLogger(AlertEvaluationService.class);

    private final AlertLogRepository alertLogRepository;
    private final AlertProperties alertProperties;
    private final SimpMessagingTemplate messagingTemplate;

    // Deduplication / hysteresis state per device
    private final Map<String, Boolean> lowWaterActive = new ConcurrentHashMap<>();
    private final Map<String, Boolean> highTdsActive = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastHighTdsAlertAt = new ConcurrentHashMap<>();
    private final Map<String, Boolean> sensorFaultActive = new ConcurrentHashMap<>();

    public AlertEvaluationService(
            AlertLogRepository alertLogRepository,
            AlertProperties alertProperties,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.alertLogRepository = alertLogRepository;
        this.alertProperties = alertProperties;
        this.messagingTemplate = messagingTemplate;
    }

    public List<AlertPayload> evaluateTelemetry(String deviceId, TelemetryPayload payload, Instant timestamp) {
        List<AlertPayload> triggered = new ArrayList<>();

        if (payload.waterLevel() != null) {
            evaluateLowWater(deviceId, payload.waterLevel(), timestamp).ifPresent(triggered::add);
        }

        if (payload.tds() != null) {
            evaluateHighTds(deviceId, payload.tds(), timestamp).ifPresent(triggered::add);
        }

        evaluateSensorFault(deviceId, payload.sensorError(), payload.temperature(), timestamp)
                .ifPresent(triggered::add);

        return triggered;
    }

    public Optional<AlertPayload> evaluateStatusChange(
            String deviceId,
            String previousStatus,
            String newStatus,
            Instant timestamp
    ) {
        if ("ONLINE".equalsIgnoreCase(newStatus)) {
            resolveOpenAlerts(deviceId, TYPE_DEVICE_OFFLINE);
            return Optional.empty();
        }

        if ("ONLINE".equalsIgnoreCase(previousStatus) && "OFFLINE".equalsIgnoreCase(newStatus)) {
            String message = String.format("Device %s went OFFLINE", deviceId);
            return Optional.of(recordAndBroadcastAlert(deviceId, TYPE_DEVICE_OFFLINE, message, 0.0, timestamp));
        }

        return Optional.empty();
    }

    private Optional<AlertPayload> evaluateLowWater(String deviceId, double waterLevel, Instant timestamp) {
        boolean isActive = lowWaterActive.computeIfAbsent(
                deviceId,
                id -> !alertLogRepository.findByDeviceIdAndTypeAndResolvedFalse(id, TYPE_LOW_WATER).isEmpty()
        );

        if (waterLevel < alertProperties.getLowWaterThreshold()) {
            if (!isActive) {
                lowWaterActive.put(deviceId, true);
                String message = String.format(
                        Locale.US,
                        "Water level dropped to %.1f%% (below %.0f%% threshold)",
                        waterLevel,
                        alertProperties.getLowWaterThreshold()
                );
                return Optional.of(recordAndBroadcastAlert(deviceId, TYPE_LOW_WATER, message, waterLevel, timestamp));
            }
        } else if (waterLevel > alertProperties.getLowWaterResetThreshold()) {
            if (isActive) {
                log.info("Resetting LOW_WATER alert state for {} (water_level={}%)", deviceId, waterLevel);
                lowWaterActive.put(deviceId, false);
                resolveOpenAlerts(deviceId, TYPE_LOW_WATER);
            }
        }

        return Optional.empty();
    }

    private Optional<AlertPayload> evaluateHighTds(String deviceId, double tds, Instant timestamp) {
        boolean isActive = highTdsActive.computeIfAbsent(
                deviceId,
                id -> !alertLogRepository.findByDeviceIdAndTypeAndResolvedFalse(id, TYPE_HIGH_TDS).isEmpty()
        );

        if (tds > alertProperties.getHighTdsThreshold()) {
            Instant lastAlert = lastHighTdsAlertAt.get(deviceId);
            boolean cooldownElapsed = lastAlert == null
                    || Duration.between(lastAlert, timestamp).getSeconds() >= alertProperties.getHighTdsCooldownSec();

            if (!isActive && cooldownElapsed) {
                highTdsActive.put(deviceId, true);
                lastHighTdsAlertAt.put(deviceId, timestamp);
                String message = String.format(
                        Locale.US,
                        "Water TDS spiked to %.1f ppm (above %.0f ppm threshold)",
                        tds,
                        alertProperties.getHighTdsThreshold()
                );
                return Optional.of(recordAndBroadcastAlert(deviceId, TYPE_HIGH_TDS, message, tds, timestamp));
            }
        } else if (tds <= alertProperties.getHighTdsResetThreshold()) {
            if (isActive) {
                log.info("Resetting HIGH_TDS alert state for {} (tds={} ppm)", deviceId, tds);
                highTdsActive.put(deviceId, false);
                resolveOpenAlerts(deviceId, TYPE_HIGH_TDS);
            }
        }

        return Optional.empty();
    }

    private Optional<AlertPayload> evaluateSensorFault(
            String deviceId,
            Boolean sensorErrorFlag,
            Double temperature,
            Instant timestamp
    ) {
        boolean flagFault = Boolean.TRUE.equals(sensorErrorFlag);
        boolean tempOutOfRange = temperature != null
                && (temperature < MIN_VALID_TEMP_C || temperature > MAX_VALID_TEMP_C);
        boolean faultDetected = flagFault || tempOutOfRange;

        boolean isActive = sensorFaultActive.computeIfAbsent(
                deviceId,
                id -> !alertLogRepository.findByDeviceIdAndTypeAndResolvedFalse(id, TYPE_SENSOR_FAULT).isEmpty()
        );

        if (faultDetected) {
            if (!isActive) {
                sensorFaultActive.put(deviceId, true);
                double reportedValue = temperature != null ? temperature : -99.0;
                String message = tempOutOfRange
                        ? String.format(
                                Locale.US,
                                "Sensor fault detected on %s: temperature reading %.1f°C out of valid range [%.0f°C, %.0f°C]",
                                deviceId,
                                temperature,
                                MIN_VALID_TEMP_C,
                                MAX_VALID_TEMP_C
                        )
                        : String.format("Sensor fault flag reported by %s (sensor_error=true)", deviceId);
                return Optional.of(recordAndBroadcastAlert(deviceId, TYPE_SENSOR_FAULT, message, reportedValue, timestamp));
            }
        } else if (isActive) {
            log.info("Resetting SENSOR_FAULT alert state for {} (temp={}C, sensor_error=false)", deviceId, temperature);
            sensorFaultActive.put(deviceId, false);
            resolveOpenAlerts(deviceId, TYPE_SENSOR_FAULT);
        }

        return Optional.empty();
    }

    private AlertPayload recordAndBroadcastAlert(
            String deviceId,
            String type,
            String message,
            double value,
            Instant timestamp
    ) {
        AlertLog alertLog = new AlertLog(deviceId, type, message, value, timestamp);
        AlertLog saved = alertLogRepository.save(alertLog);

        log.warn("Triggered alert [{}] for {}: {} (value={})", type, deviceId, message, value);
        broadcastAlertAfterCommit(AlertLogDto.from(saved));

        return new AlertPayload(deviceId, type, message, value, timestamp);
    }

    private void resolveOpenAlerts(String deviceId, String type) {
        List<AlertLog> openAlerts = alertLogRepository.findByDeviceIdAndTypeAndResolvedFalse(deviceId, type);
        if (!openAlerts.isEmpty()) {
            for (AlertLog alert : openAlerts) {
                alert.setResolved(true);
            }
            alertLogRepository.saveAll(openAlerts);
            for (AlertLog alert : openAlerts) {
                broadcastAlertAfterCommit(AlertLogDto.from(alert));
            }
            log.info("Resolved {} open {} alert(s) for {}", openAlerts.size(), type, deviceId);
        }
    }

    private void broadcastAlertAfterCommit(AlertLogDto dto) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    messagingTemplate.convertAndSend("/topic/alerts", dto);
                }
            });
        } else {
            messagingTemplate.convertAndSend("/topic/alerts", dto);
        }
    }
}
