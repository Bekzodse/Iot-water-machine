package com.watervending.telemetry.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "mqtt")
public class MqttProperties {

    private String brokerUrl = "tcp://localhost:1883";
    private String clientId = "water-vending-backend";
    private int keepAliveSec = 30;
    private int connectionTimeoutSec = 10;
    private long reconnectDelayMs = 3000;

    public String getBrokerUrl() {
        return brokerUrl;
    }

    public void setBrokerUrl(String brokerUrl) {
        this.brokerUrl = brokerUrl;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public int getKeepAliveSec() {
        return keepAliveSec;
    }

    public void setKeepAliveSec(int keepAliveSec) {
        this.keepAliveSec = keepAliveSec;
    }

    public int getConnectionTimeoutSec() {
        return connectionTimeoutSec;
    }

    public void setConnectionTimeoutSec(int connectionTimeoutSec) {
        this.connectionTimeoutSec = connectionTimeoutSec;
    }

    public long getReconnectDelayMs() {
        return reconnectDelayMs;
    }

    public void setReconnectDelayMs(long reconnectDelayMs) {
        this.reconnectDelayMs = reconnectDelayMs;
    }
}
