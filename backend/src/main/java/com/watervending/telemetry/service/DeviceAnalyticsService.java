package com.watervending.telemetry.service;

import com.watervending.telemetry.config.PricingProperties;
import com.watervending.telemetry.dto.DeviceAnalyticsDto;
import com.watervending.telemetry.entity.Device;
import com.watervending.telemetry.entity.TelemetryRecord;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class DeviceAnalyticsService {

    private static final int FORECAST_SAMPLE_SIZE = 15;
    private static final long MAX_INTERVAL_SEC = 7200L; // Skip multi-hour offline gaps

    private final TelemetryRecordRepository telemetryRecordRepository;
    private final PricingProperties pricingProperties;

    public DeviceAnalyticsService(
            TelemetryRecordRepository telemetryRecordRepository,
            PricingProperties pricingProperties
    ) {
        this.telemetryRecordRepository = telemetryRecordRepository;
        this.pricingProperties = pricingProperties;
    }

    @Transactional(readOnly = true)
    public DeviceAnalyticsDto computeForDevice(Device device) {
        String deviceId = device.getDeviceId();
        List<TelemetryRecord> recentDesc = new ArrayList<>(
                telemetryRecordRepository.findByDeviceIdOrderByTimestampDesc(
                        deviceId, PageRequest.of(0, FORECAST_SAMPLE_SIZE)
                )
        );
        Collections.reverse(recentDesc);

        long bufferedCount = telemetryRecordRepository.countByDeviceIdAndBufferedTrue(deviceId);
        long pricePerLiter = pricingProperties.getUzsPerLiter();
        double tankCapacity = pricingProperties.getTankCapacityLiters();
        double litersSold = device.getLitersSold() != null ? Math.max(0.0, device.getLitersSold()) : 0.0;
        long dailyRevenueUzs = Math.round(litersSold * pricePerLiter);

        double totalDropPct = 0.0;
        double totalLitersConsumed = 0.0;
        long totalElapsedSec = 0L;
        int validIntervals = 0;

        for (int i = 1; i < recentDesc.size(); i++) {
            TelemetryRecord prev = recentDesc.get(i - 1);
            TelemetryRecord curr = recentDesc.get(i);

            if (prev.getTimestamp() == null || curr.getTimestamp() == null) {
                continue;
            }
            long dtSec = Duration.between(prev.getTimestamp(), curr.getTimestamp()).getSeconds();
            if (dtSec <= 0 || dtSec > MAX_INTERVAL_SEC) {
                continue;
            }

            Double prevLevel = prev.getWaterLevel();
            Double currLevel = curr.getWaterLevel();
            if (prevLevel == null || currLevel == null) {
                continue;
            }

            double dropPct = prevLevel - currLevel;
            // Ignore refill jumps where tank water level increased, and empty-tank idle intervals
            if (dropPct < 0.0 || (prevLevel <= 0.0 && currLevel <= 0.0)) {
                continue;
            }

            double soldDelta = (prev.getLitersSold() != null && curr.getLitersSold() != null
                    && curr.getLitersSold() > prev.getLitersSold())
                    ? (curr.getLitersSold() - prev.getLitersSold())
                    : 0.0;

            double deltaLiters;
            double effectiveDropPct = dropPct;
            if (soldDelta > 0.0) {
                deltaLiters = soldDelta;
                if (effectiveDropPct == 0.0 && tankCapacity > 0.0) {
                    effectiveDropPct = (soldDelta / tankCapacity) * 100.0;
                }
            } else {
                deltaLiters = (dropPct / 100.0) * tankCapacity;
            }

            totalDropPct += effectiveDropPct;
            totalLitersConsumed += deltaLiters;
            totalElapsedSec += dtSec;
            validIntervals++;
        }

        boolean isOnline = "ONLINE".equalsIgnoreCase(device.getStatus());
        boolean isLocked = Boolean.TRUE.equals(device.getLocked());
        Double currentWaterLevel = device.getWaterLevel();

        Double ratePctPerHour = null;
        Double rateLitersPerHour = null;
        Double estimatedHoursRemaining = null;

        if (validIntervals > 0 && totalElapsedSec > 0) {
            double hours = totalElapsedSec / 3600.0;
            double rawRatePctPerHour = totalDropPct / hours;
            double rawRateLitersPerHour = totalLitersConsumed / hours;
            ratePctPerHour = round2(rawRatePctPerHour);
            rateLitersPerHour = round2(rawRateLitersPerHour);

            if (isOnline && !isLocked && currentWaterLevel != null) {
                if (currentWaterLevel <= 0.0) {
                    estimatedHoursRemaining = 0.0;
                } else if (rawRatePctPerHour > 0.0) {
                    estimatedHoursRemaining = round2(currentWaterLevel / rawRatePctPerHour);
                }
            }
        } else if (isOnline && !isLocked && currentWaterLevel != null && currentWaterLevel <= 0.0) {
            estimatedHoursRemaining = 0.0;
        }

        return new DeviceAnalyticsDto(
                deviceId,
                rateLitersPerHour,
                ratePctPerHour,
                estimatedHoursRemaining,
                dailyRevenueUzs,
                pricePerLiter,
                bufferedCount,
                recentDesc.size(),
                Instant.now()
        );
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
