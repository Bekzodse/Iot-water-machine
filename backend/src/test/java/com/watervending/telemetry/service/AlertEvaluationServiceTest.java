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

        // Drops below 15% -> triggers alert
        List<AlertPayload> first = service.evaluateTelemetry("vending-02", telemetry("vending-02", 14.2, 42.0, t0), t0);
        assertThat(first).hasSize(1);
        assertThat(first.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_LOW_WATER);

        // Still below 15% -> deduplicated (no spam)
        List<AlertPayload> second = service.evaluateTelemetry("vending-02", telemetry("vending-02", 12.0, 42.0, t0.plusSeconds(5)), t0.plusSeconds(5));
        assertThat(second).isEmpty();

        // Still <= 20% -> flag stays active
        List<AlertPayload> third = service.evaluateTelemetry("vending-02", telemetry("vending-02", 18.0, 42.0, t0.plusSeconds(10)), t0.plusSeconds(10));
        assertThat(third).isEmpty();

        // Refilled above 20% -> resets flag
        service.evaluateTelemetry("vending-02", telemetry("vending-02", 100.0, 42.0, t0.plusSeconds(15)), t0.plusSeconds(15));

        // Drops below 15% again -> triggers again
        List<AlertPayload> fourth = service.evaluateTelemetry("vending-02", telemetry("vending-02", 14.0, 42.0, t0.plusSeconds(20)), t0.plusSeconds(20));
        assertThat(fourth).hasSize(1);
        assertThat(fourth.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_LOW_WATER);

        verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/alerts"), any(Object.class));
    }

    @Test
    void deviceOfflineTriggersOnlyOnOnlineToOfflineTransition() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        // Initial OFFLINE (null -> OFFLINE) does not alert
        assertThat(service.evaluateStatusChange("vending-01", null, "OFFLINE", t0)).isEmpty();

        // ONLINE -> OFFLINE triggers alert
        Optional<AlertPayload> alert = service.evaluateStatusChange("vending-01", "ONLINE", "OFFLINE", t0.plusSeconds(5));
        assertThat(alert).isPresent();
        assertThat(alert.get().type()).isEqualTo(AlertEvaluationService.TYPE_DEVICE_OFFLINE);

        // OFFLINE -> OFFLINE does not duplicate
        assertThat(service.evaluateStatusChange("vending-01", "OFFLINE", "OFFLINE", t0.plusSeconds(10))).isEmpty();
    }

    @Test
    void highTdsTriggersWithDeduplicationAndCooldown() {
        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");

        // TDS > 80 -> triggers
        List<AlertPayload> first = service.evaluateTelemetry("vending-01", telemetry("vending-01", 80.0, 120.5, t0), t0);
        assertThat(first).hasSize(1);
        assertThat(first.get(0).type()).isEqualTo(AlertEvaluationService.TYPE_HIGH_TDS);

        // Repeated high TDS -> deduplicated
        assertThat(service.evaluateTelemetry("vending-01", telemetry("vending-01", 79.0, 130.0, t0.plusSeconds(5)), t0.plusSeconds(5))).isEmpty();

        // Normalizes to 45 ppm then spikes within 60s cooldown -> suppressed by cooldown
        service.evaluateTelemetry("vending-01", telemetry("vending-01", 78.0, 45.0, t0.plusSeconds(10)), t0.plusSeconds(10));
        assertThat(service.evaluateTelemetry("vending-01", telemetry("vending-01", 77.0, 110.0, t0.plusSeconds(20)), t0.plusSeconds(20))).isEmpty();

        // Normalizes and spikes after 60s cooldown -> triggers again
        service.evaluateTelemetry("vending-01", telemetry("vending-01", 76.0, 45.0, t0.plusSeconds(25)), t0.plusSeconds(25));
        List<AlertPayload> afterCooldown = service.evaluateTelemetry("vending-01", telemetry("vending-01", 75.0, 115.0, t0.plusSeconds(65)), t0.plusSeconds(65));
        assertThat(afterCooldown).hasSize(1);
    }

    private static TelemetryPayload telemetry(String deviceId, double waterLevel, double tds, Instant ts) {
        return new TelemetryPayload(deviceId, waterLevel, tds, 14.0, 50.0, false, 100L, ts);
    }
}
