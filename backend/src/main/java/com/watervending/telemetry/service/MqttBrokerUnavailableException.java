package com.watervending.telemetry.service;

public class MqttBrokerUnavailableException extends RuntimeException {

    public MqttBrokerUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
