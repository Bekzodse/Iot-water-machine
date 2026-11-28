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
            if (dtSec <= 0) {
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

            double deltaLiters;
            if (prev.getLitersSold() != null && curr.getLitersSold() != null
                    && curr.getLitersSold() >= prev.getLitersSold()) {
                deltaLiters = curr.getLitersSold() - prev.getLitersSold();
            } else {
                deltaLiters = (dropPct / 100.0) * pricingProperties.getTankCapacityLiters();
            }

            totalDropPct += dropPct;
            totalLitersConsumed += deltaLiters;
            totalElapsedSec += dtSec;
            validIntervals++;
        }

        Double ratePctPerHour = null;
        Double rateLitersPerHour = null;
        Double estimatedHoursRemaining = null;

        if (validIntervals > 0 && totalElapsedSec > 0) {
            double hours = totalElapsedSec / 3600.0;
            ratePctPerHour = round2(totalDropPct / hours);
            rateLitersPerHour = round2(totalLitersConsumed / hours);

            boolean isOnline = "ONLINE".equalsIgnoreCase(device.getStatus());
            boolean isLocked = Boolean.TRUE.equals(device.getLocked());
            Double currentWaterLevel = device.getWaterLevel();

            if (isOnline && !isLocked && currentWaterLevel != null && ratePctPerHour > 0.0) {
                estimatedHoursRemaining = round2(Math.max(0.0, currentWaterLevel) / ratePctPerHour);
            }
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
