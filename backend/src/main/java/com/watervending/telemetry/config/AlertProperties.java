package com.watervending.telemetry.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "alerts")
public class AlertProperties {

    private double lowWaterThreshold = 15.0;
    private double lowWaterResetThreshold = 20.0;
    private double highTdsThreshold = 80.0;
    private double highTdsResetThreshold = 75.0;
    private long highTdsCooldownSec = 60;

    public double getLowWaterThreshold() {
        return lowWaterThreshold;
    }

    public void setLowWaterThreshold(double lowWaterThreshold) {
        this.lowWaterThreshold = lowWaterThreshold;
    }

    public double getLowWaterResetThreshold() {
        return lowWaterResetThreshold;
    }

    public void setLowWaterResetThreshold(double lowWaterResetThreshold) {
        this.lowWaterResetThreshold = lowWaterResetThreshold;
    }

    public double getHighTdsThreshold() {
        return highTdsThreshold;
    }

    public void setHighTdsThreshold(double highTdsThreshold) {
        this.highTdsThreshold = highTdsThreshold;
    }

    public double getHighTdsResetThreshold() {
        return highTdsResetThreshold;
    }

    public void setHighTdsResetThreshold(double highTdsResetThreshold) {
        this.highTdsResetThreshold = highTdsResetThreshold;
    }

    public long getHighTdsCooldownSec() {
        return highTdsCooldownSec;
    }

    public void setHighTdsCooldownSec(long highTdsCooldownSec) {
        this.highTdsCooldownSec = highTdsCooldownSec;
    }
}
