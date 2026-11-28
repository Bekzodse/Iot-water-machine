package com.watervending.telemetry.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.pricing")
public class PricingProperties {

    private long uzsPerLiter = 500L;
    private double tankCapacityLiters = 500.0;

    public long getUzsPerLiter() {
        return uzsPerLiter;
    }

    public void setUzsPerLiter(long uzsPerLiter) {
        this.uzsPerLiter = uzsPerLiter;
    }

    public double getTankCapacityLiters() {
        return tankCapacityLiters;
    }

    public void setTankCapacityLiters(double tankCapacityLiters) {
        this.tankCapacityLiters = tankCapacityLiters;
    }
}
