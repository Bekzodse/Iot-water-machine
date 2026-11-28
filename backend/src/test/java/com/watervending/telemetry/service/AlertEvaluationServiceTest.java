package com.watervending.telemetry.service;

import com.watervending.telemetry.config.AlertProperties;
import com.watervending.telemetry.dto.AlertPayload;
import com.watervending.telemetry.dto.TelemetryPayload;
import com.watervending.telemetry.entity.AlertLog;
import com.watervending.telemetry.repository.AlertLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AlertEvaluationServiceTest {

    private AlertLogRepository alertLogRepository;
    private SimpMessagingTemplate messagingTemplate;
    private AlertEvaluationService service;

    @BeforeEach
    void setUp() {
        alertLogRepository = mock(AlertLogRepository.class);
        messagingTemplate = mock(SimpMessagingTemplate.class);
        when(alertLogRepository.findByDeviceIdAndTypeAndResolvedFalse(any(), any()))
                .thenReturn(Collections.emptyList());
        when(alertLogRepository.save(any(AlertLog.class))).thenAnswer(inv -> {
            AlertLog log = inv.getArgument(0);
            log.setId(1L);
            return log;
        });

        AlertProperties props = new AlertProperties();
        service = new AlertEvaluationService(alertLogRepository, props, messagingTemplate);
    }

    @Test
    void lowWaterTriggersOnceUntilRefilledAbove20() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        List<AlertPayload> first = service.evaluateTelemetry("vending-02", telemetry("vending-02", 14.2, 42.0, 14.0, false, t0), t0);
        assertThat(first).hasSize(1);
        assertThat(first.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_LOW_WATER);

        List<AlertPayload> second = service.evaluateTelemetry("vending-02", telemetry("vending-02", 12.0, 42.0, 14.0, false, t0.plusSeconds(5)), t0.plusSeconds(5));
        assertThat(second).isEmpty();

        List<AlertPayload> third = service.evaluateTelemetry("vending-02", telemetry("vending-02", 18.0, 42.0, 14.0, false, t0.plusSeconds(10)), t0.plusSeconds(10));
        assertThat(third).isEmpty();

        service.evaluateTelemetry("vending-02", telemetry("vending-02", 100.0, 42.0, 14.0, false, t0.plusSeconds(15)), t0.plusSeconds(15));

        List<AlertPayload> fourth = service.evaluateTelemetry("vending-02", telemetry("vending-02", 14.0, 42.0, 14.0, false, t0.plusSeconds(20)), t0.plusSeconds(20));
        assertThat(fourth).hasSize(1);
        assertThat(fourth.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_LOW_WATER);

        verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/alerts"), any(Object.class));
    }

    @Test
    void deviceOfflineTriggersOnlyOnOnlineToOfflineTransition() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        assertThat(service.evaluateStatusChange("vending-01", null, "OFFLINE", t0)).isEmpty();

        Optional<AlertPayload> alert = service.evaluateStatusChange("vending-01", "ONLINE", "OFFLINE", t0.plusSeconds(5));
        assertThat(alert).isPresent();
        assertThat(alert.get().type()).isEqualTo(AlertEvaluationService.TYPE_DEVICE_OFFLINE);

        assertThat(service.evaluateStatusChange("vending-01", "OFFLINE", "OFFLINE", t0.plusSeconds(10))).isEmpty();
    }

    @Test
    void highTdsTriggersWithDeduplicationAndCooldown() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        List<AlertPayload> first = service.evaluateTelemetry("vending-01", telemetry("vending-01", 80.0, 120.5, 14.0, false, t0), t0);
        assertThat(first).hasSize(1);
        assertThat(first.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_HIGH_TDS);

        assertThat(service.evaluateTelemetry("vending-01", telemetry("vending-01", 79.0, 130.0, 14.0, false, t0.plusSeconds(5)), t0.plusSeconds(5))).isEmpty();

        service.evaluateTelemetry("vending-01", telemetry("vending-01", 78.0, 45.0, 14.0, false, t0.plusSeconds(10)), t0.plusSeconds(10));
        assertThat(service.evaluateTelemetry("vending-01", telemetry("vending-01", 77.0, 110.0, 14.0, false, t0.plusSeconds(20)), t0.plusSeconds(20))).isEmpty();

        service.evaluateTelemetry("vending-01", telemetry("vending-01", 76.0, 45.0, 14.0, false, t0.plusSeconds(25)), t0.plusSeconds(25));
        List<AlertPayload> afterCooldown = service.evaluateTelemetry("vending-01", telemetry("vending-01", 75.0, 115.0, 14.0, false, t0.plusSeconds(65)), t0.plusSeconds(65));
        assertThat(afterCooldown).hasSize(1);
    }

    @Test
    void sensorFaultTriggersOnSensorErrorOrInvalidTempAndResetsOnRecovery() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        // Temp -99.0 and sensor_error=true -> triggers SENSOR_FAULT once
        List<AlertPayload> fault1 = service.evaluateTelemetry("vending-01", telemetry("vending-01", 80.0, 45.0, -99.0, true, t0), t0);
        assertThat(fault1).hasSize(1);
        assertThat(fault1.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_SENSOR_FAULT);

        // Second fault cycle -> deduplicated
        List<AlertPayload> fault2 = service.evaluateTelemetry("vending-01", telemetry("vending-01", 79.0, 45.0, -99.0, true, t0.plusSeconds(5)), t0.plusSeconds(5));
        assertThat(fault2).isEmpty();

        // Recovery to normal temp & sensor_error=false -> resets
        List<AlertPayload> normal = service.evaluateTelemetry("vending-01", telemetry("vending-01", 78.0, 45.0, 14.2, false, t0.plusSeconds(10)), t0.plusSeconds(10));
        assertThat(normal).isEmpty();

        // Over-range temperature (> 60C) even with sensor_error=false -> triggers SENSOR_FAULT again
        List<AlertPayload> overheat = service.evaluateTelemetry("vending-01", telemetry("vending-01", 77.0, 45.0, 68.5, false, t0.plusSeconds(15)), t0.plusSeconds(15));
        assertThat(overheat).hasSize(1);
        assertThat(overheat.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_SENSOR_FAULT);
    }

    private static TelemetryPayload telemetry(
            String deviceId,
            double waterLevel,
            double tds,
            double temp,
            boolean sensorError,
            Instant ts
    ) {
        return new TelemetryPayload(deviceId, waterLevel, tds, temp, 50.0, false, 100L, ts, sensorError, false);
    }
}
