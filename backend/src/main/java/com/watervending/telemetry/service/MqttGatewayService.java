package com.watervending.telemetry.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.watervending.telemetry.config.MqttProperties;
import com.watervending.telemetry.dto.AlertPayload;
import com.watervending.telemetry.dto.CommandAckPayload;
import com.watervending.telemetry.dto.TelemetryPayload;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class MqttGatewayService implements MqttCallbackExtended {

    private static final Logger log = LoggerFactory.getLogger(MqttGatewayService.class);

    private static final String TELEMETRY_TOPIC_FILTER = "vending/+/telemetry";
    private static final String STATUS_TOPIC_FILTER = "vending/+/status";
    private static final String ACK_TOPIC_FILTER = "vending/+/ack";

    private final MqttProperties mqttProperties;
    private final ObjectMapper objectMapper;
    private final TelemetryProcessingService telemetryProcessingService;

    // Single-threaded worker preserves per-device ordering and avoids Paho callback deadlocks
    private final ExecutorService messageExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mqtt-message-worker");
        thread.setDaemon(true);
        return thread;
    });

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mqtt-lifecycle-worker");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile MqttClient mqttClient;

    public MqttGatewayService(
            MqttProperties mqttProperties,
            ObjectMapper objectMapper,
            TelemetryProcessingService telemetryProcessingService
    ) {
        this.mqttProperties = mqttProperties;
        this.objectMapper = objectMapper;
        this.telemetryProcessingService = telemetryProcessingService;
    }

    @PostConstruct
    public void start() {
        lifecycleExecutor.submit(this::connectLoop);
    }

    private void connectLoop() {
        while (running.get()) {
            try {
                if (mqttClient == null) {
                    mqttClient = new MqttClient(
                            mqttProperties.getBrokerUrl(),
                            mqttProperties.getClientId(),
                            new MemoryPersistence()
                    );
                    mqttClient.setCallback(this);
                }

                if (!mqttClient.isConnected()) {
                    MqttConnectOptions options = new MqttConnectOptions();
                    options.setAutomaticReconnect(true);
                    options.setCleanSession(true);
                    options.setKeepAliveInterval(mqttProperties.getKeepAliveSec());
                    options.setConnectionTimeout(mqttProperties.getConnectionTimeoutSec());
                    options.setMaxInflight(100);
                    if (mqttProperties.getUsername() != null && !mqttProperties.getUsername().isBlank()) {
                        options.setUserName(mqttProperties.getUsername().trim());
                        if (mqttProperties.getPassword() != null) {
                            options.setPassword(mqttProperties.getPassword().toCharArray());
                        }
                    }

                    log.info("Connecting to MQTT broker at {} as clientId={} (user={})",
                            mqttProperties.getBrokerUrl(),
                            mqttProperties.getClientId(),
                            (mqttProperties.getUsername() != null && !mqttProperties.getUsername().isBlank())
                                    ? mqttProperties.getUsername().trim()
                                    : "anonymous");
                    mqttClient.connect(options);
                    log.info("Connected to MQTT broker at {}", mqttProperties.getBrokerUrl());
                }
                return;
            } catch (MqttException ex) {
                log.warn("MQTT broker unavailable ({}); retrying in {} ms",
                        ex.getMessage(), mqttProperties.getReconnectDelayMs());
            } catch (Throwable ex) {
                log.error("Unexpected error during MQTT connect loop ({}); retrying in {} ms",
                        ex.getMessage(), mqttProperties.getReconnectDelayMs(), ex);
            }

            try {
                Thread.sleep(mqttProperties.getReconnectDelayMs());
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public void connectComplete(boolean reconnect, String serverURI) {
        log.info("MQTT {} complete to {}", reconnect ? "reconnection" : "connection", serverURI);
        lifecycleExecutor.submit(this::subscribeToTopics);
    }

    private void subscribeToTopics() {
        while (running.get() && mqttClient != null && mqttClient.isConnected()) {
            try {
                mqttClient.subscribe(
                        new String[]{TELEMETRY_TOPIC_FILTER, STATUS_TOPIC_FILTER, ACK_TOPIC_FILTER},
                        new int[]{1, 1, 1}
                );
                log.info("Subscribed to MQTT topics: {}, {}, {}",
                        TELEMETRY_TOPIC_FILTER, STATUS_TOPIC_FILTER, ACK_TOPIC_FILTER);
                return;
            } catch (MqttException ex) {
                log.error("Failed to subscribe to MQTT topics ({}); retrying in {} ms",
                        ex.getMessage(), mqttProperties.getReconnectDelayMs());
                try {
                    Thread.sleep(mqttProperties.getReconnectDelayMs());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        log.warn("MQTT connection lost: {}", cause != null ? cause.getMessage() : "unknown reason");
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        String payload = new String(message.getPayload(), StandardCharsets.UTF_8);
        messageExecutor.submit(() -> handleIncomingMessage(topic, payload));
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
        // No-op
    }

    private void handleIncomingMessage(String topic, String payload) {
        String[] parts = topic.split("/");
        if (parts.length != 3 || !"vending".equals(parts[0])) {
            log.debug("Ignoring message on unrecognized topic: {}", topic);
            return;
        }

        String deviceId = parts[1];
        String channel = parts[2];

        try {
            if ("telemetry".equals(channel)) {
                TelemetryPayload telemetry = objectMapper.readValue(payload, TelemetryPayload.class);
                if (telemetry == null) {
                    log.warn("Ignoring null telemetry JSON on topic {}", topic);
                    return;
                }
                List<AlertPayload> alerts = telemetryProcessingService.processTelemetry(deviceId, telemetry);
                alerts.forEach(this::publishAlert);
            } else if ("status".equals(channel)) {
                Optional<AlertPayload> alert = telemetryProcessingService.processStatus(deviceId, payload);
                alert.ifPresent(this::publishAlert);
            } else if ("ack".equals(channel)) {
                CommandAckPayload ack = objectMapper.readValue(payload, CommandAckPayload.class);
                if (ack == null) {
                    log.warn("Ignoring null ACK JSON on topic {}", topic);
                    return;
                }
                telemetryProcessingService.processCommandAck(deviceId, ack);
            }
        } catch (JsonProcessingException ex) {
            log.warn("Malformed JSON on topic {}: {}", topic, ex.getMessage());
        } catch (Exception ex) {
            log.error("Error processing MQTT message on topic {}: {}", topic, ex.getMessage(), ex);
        }
    }

    public void publishAlert(AlertPayload alert) {
        String topic = String.format("vending/%s/alert", alert.deviceId());
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(alert);
            publish(topic, bytes, 1, false);
            log.info("Published alert [{}] to MQTT topic {}", alert.type(), topic);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize alert payload for {}: {}", alert.deviceId(), ex.getMessage());
        } catch (MqttException ex) {
            log.error("Failed to publish alert to {}: {}", topic, ex.getMessage());
        }
    }

    public void publishCommand(String commandId, String deviceId, String action, Instant timestamp) {
        String topic = String.format("vending/%s/command", deviceId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("command_id", commandId);
        body.put("action", action);
        body.put("timestamp", timestamp);

        try {
            byte[] bytes = objectMapper.writeValueAsBytes(body);
            publish(topic, bytes, 1, false);
            log.info("Published command '{}' (command_id={}) to MQTT topic {}", action, commandId, topic);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize command payload", ex);
        } catch (MqttException ex) {
            throw new MqttBrokerUnavailableException("Failed to publish command to MQTT broker: " + ex.getMessage(), ex);
        }
    }

    private void publish(String topic, byte[] payload, int qos, boolean retained) throws MqttException {
        MqttClient client = this.mqttClient;
        if (client == null || !client.isConnected()) {
            throw new MqttException(MqttException.REASON_CODE_CLIENT_NOT_CONNECTED);
        }
        MqttMessage msg = new MqttMessage(payload);
        msg.setQos(qos);
        msg.setRetained(retained);
        client.publish(topic, msg);
    }

    @PreDestroy
    public void shutdown() {
        running.set(false);
        shutdownExecutor(messageExecutor);
        shutdownExecutor(lifecycleExecutor);
        if (mqttClient != null) {
            try {
                if (mqttClient.isConnected()) {
                    mqttClient.disconnect();
                }
                mqttClient.close();
            } catch (MqttException ex) {
                log.debug("Error closing MQTT client: {}", ex.getMessage());
            }
        }
    }

    private static void shutdownExecutor(ExecutorService executor) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ie) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
