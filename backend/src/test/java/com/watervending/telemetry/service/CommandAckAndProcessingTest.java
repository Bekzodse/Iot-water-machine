package com.watervending.telemetry.service;

import com.watervending.telemetry.config.AlertProperties;
import com.watervending.telemetry.config.PricingProperties;
import com.watervending.telemetry.dto.CommandAckDto;
import com.watervending.telemetry.dto.CommandAckPayload;
import com.watervending.telemetry.dto.CommandResponse;
import com.watervending.telemetry.entity.CommandLog;
import com.watervending.telemetry.repository.AlertLogRepository;
import com.watervending.telemetry.repository.CommandLogRepository;
import com.watervending.telemetry.repository.DeviceRepository;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommandAckAndProcessingTest {

    @Test
    void sendCommandCreatesPendingLogAndAckTransitionsToExecutedAndBroadcastsOnce() {
        DeviceRepository deviceRepo = mock(DeviceRepository.class);
        TelemetryRecordRepository telemetryRepo = mock(TelemetryRecordRepository.class);
        AlertLogRepository alertRepo = mock(AlertLogRepository.class);
        CommandLogRepository commandRepo = mock(CommandLogRepository.class);
        MqttGatewayService mqttGateway = mock(MqttGatewayService.class);
        SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
        DeviceAnalyticsService analyticsService = new DeviceAnalyticsService(telemetryRepo, new PricingProperties());

        when(deviceRepo.existsById("vending-01")).thenReturn(true);
        when(commandRepo.save(any(CommandLog.class))).thenAnswer(inv -> inv.getArgument(0));

        DeviceService deviceService = new DeviceService(
                deviceRepo, telemetryRepo, alertRepo, commandRepo, analyticsService, mqttGateway
        );

        // 1. Dispatch fault injection command -> returns PENDING + UUID commandId
        CommandResponse response = deviceService.sendCommand("vending-01", "SIMULATE_TDS_SPIKE");
        assertThat(response.commandId()).isNotBlank();
        assertThat(response.status()).isEqualTo(CommandLog.STATUS_PENDING);
        assertThat(response.action()).isEqualTo("SIMULATE_TDS_SPIKE");

        ArgumentCaptor<CommandLog> savedPendingCaptor = ArgumentCaptor.forClass(CommandLog.class);
        verify(commandRepo).save(savedPendingCaptor.capture());
        CommandLog pendingLog = savedPendingCaptor.getValue();
        assertThat(pendingLog.getCommandId()).isEqualTo(response.commandId());
        assertThat(pendingLog.getStatus()).isEqualTo(CommandLog.STATUS_PENDING);

        verify(mqttGateway).publishCommand(eq(response.commandId()), eq("vending-01"), eq("SIMULATE_TDS_SPIKE"), any(Instant.class));

        // 2. Process incoming ACK -> updates CommandLog to EXECUTED and broadcasts to /topic/acks
        when(commandRepo.findById(response.commandId())).thenReturn(Optional.of(pendingLog));

        AlertEvaluationService alertEval = new AlertEvaluationService(alertRepo, new AlertProperties(), messagingTemplate);
        TelemetryProcessingService processingService = new TelemetryProcessingService(
                deviceRepo, telemetryRepo, commandRepo, alertEval, analyticsService, messagingTemplate
        );

        Instant executedAt = Instant.parse("2026-11-28T10:40:00Z");
        CommandAckPayload ackPayload = new CommandAckPayload(
                response.commandId(),
                "vending-01",
                "SIMULATE_TDS_SPIKE",
                "EXECUTED",
                "TDS spike scheduled for next 3 cycles",
                executedAt
        );

        CommandAckDto ackDto = processingService.processCommandAck("vending-01", ackPayload);
        assertThat(ackDto.commandId()).isEqualTo(response.commandId());
        assertThat(ackDto.status()).isEqualTo(CommandLog.STATUS_EXECUTED);
        assertThat(ackDto.executedAt()).isEqualTo(executedAt);
        assertThat(pendingLog.getStatus()).isEqualTo(CommandLog.STATUS_EXECUTED);

        // 3. Duplicate QoS 1 redelivery should be idempotent (no duplicate broadcast)
        processingService.processCommandAck("vending-01", ackPayload);
        verify(messagingTemplate, times(1)).convertAndSend(eq("/topic/acks"), eq(ackDto));

        // 4. Spoofed device_id on another device's ACK topic must be rejected
        CommandAckDto spoofed = processingService.processCommandAck("vending-02", ackPayload);
        assertThat(spoofed).isNull();
    }

    @Test
    void sendCommandRejectsUnknownDeviceAndInvalidDeviceId() {
        DeviceRepository deviceRepo = mock(DeviceRepository.class);
        TelemetryRecordRepository telemetryRepo = mock(TelemetryRecordRepository.class);
        AlertLogRepository alertRepo = mock(AlertLogRepository.class);
        CommandLogRepository commandRepo = mock(CommandLogRepository.class);
        MqttGatewayService mqttGateway = mock(MqttGatewayService.class);
        DeviceAnalyticsService analyticsService = new DeviceAnalyticsService(telemetryRepo, new PricingProperties());

        when(deviceRepo.existsById("vending-99")).thenReturn(false);

        DeviceService deviceService = new DeviceService(
                deviceRepo, telemetryRepo, alertRepo, commandRepo, analyticsService, mqttGateway
        );

        assertThatThrownBy(() -> deviceService.sendCommand("vending-99", "LOCK"))
                .isInstanceOf(DeviceNotFoundException.class);
        assertThatThrownBy(() -> deviceService.sendCommand("vending/+/evil", "LOCK"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
