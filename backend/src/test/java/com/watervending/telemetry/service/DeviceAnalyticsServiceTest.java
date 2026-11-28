package com.watervending.telemetry.service;

import com.watervending.telemetry.config.PricingProperties;
import com.watervending.telemetry.dto.DeviceAnalyticsDto;
import com.watervending.telemetry.entity.Device;
import com.watervending.telemetry.entity.TelemetryRecord;
import com.watervending.telemetry.repository.TelemetryRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeviceAnalyticsServiceTest {

    private TelemetryRecordRepository telemetryRepo;
    private DeviceAnalyticsService analyticsService;

    @BeforeEach
    void setUp() {
        telemetryRepo = mock(TelemetryRecordRepository.class);
        PricingProperties pricing = new PricingProperties();
        pricing.setUzsPerLiter(500L);
        pricing.setTankCapacityLiters(500.0);
        analyticsService = new DeviceAnalyticsService(telemetryRepo, pricing);
    }

    @Test
    void computesConsumptionRateForecastRevenueAndIgnoresRefillJumps() {
        Device device = new Device("vending-01", "Chilonzor");
        device.setStatus("ONLINE");
        device.setLocked(false);
        device.setWaterLevel(80.0);
        device.setLitersSold(250.0);

        Instant t0 = Instant.parse("2026-11-28T08:00:00Z");
        // Repository returns DESC (newest first):
        // Chronological: t0 (20%) -> t+1h (10%, -10%/h, +50L) -> t+2h REFILL (100%, ignored!) -> t+3h (90%, -10%/h, +50L) -> t+4h (80%, -10%/h, +50L)
        List<TelemetryRecord> desc = List.of(
                new TelemetryRecord("vending-01", 80.0, 42.0, 14.0, 250.0, t0.plusSeconds(14400), false, false),
                new TelemetryRecord("vending-01", 90.0, 42.0, 14.0, 200.0, t0.plusSeconds(10800), true, false),
                new TelemetryRecord("vending-01", 100.0, 42.0, 14.0, 150.0, t0.plusSeconds(7200), false, false),
                new TelemetryRecord("vending-01", 10.0, 42.0, 14.0, 150.0, t0.plusSeconds(3600), false, false),
                new TelemetryRecord("vending-01", 20.0, 42.0, 14.0, 100.0, t0, false, false)
        );

        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-01"), any(Pageable.class)))
                .thenReturn(desc);
        when(telemetryRepo.countByDeviceIdAndBufferedTrue("vending-01")).thenReturn(3L);

        DeviceAnalyticsDto result = analyticsService.computeForDevice(device);

        // 3 valid 1-hour intervals, each consuming 10% (50 L) -> 10%/h, 50 L/h
        assertThat(result.consumptionRatePctPerHour()).isCloseTo(10.0, within(0.01));
        assertThat(result.consumptionRateLitersPerHour()).isCloseTo(50.0, within(0.01));
        // 80% remaining at 10%/h = 8.0 hours remaining
        assertThat(result.estimatedHoursRemaining()).isCloseTo(8.0, within(0.01));
        // 250 L * 500 UZS = 125,000 UZS
        assertThat(result.dailyRevenueUzs()).isEqualTo(125_000L);
        assertThat(result.bufferedRecordsCount()).isEqualTo(3L);
        assertThat(result.samplesAnalyzed()).isEqualTo(5);
    }

    @Test
    void returnsNullEstimatedHoursWhenLockedOrOffline() {
        Device lockedDevice = new Device("vending-02", "Yunusobod");
        lockedDevice.setStatus("ONLINE");
        lockedDevice.setLocked(true);
        lockedDevice.setWaterLevel(50.0);
        lockedDevice.setLitersSold(40.0);

        Instant t0 = Instant.parse("2026-11-28T08:00:00Z");
        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-02"), any(Pageable.class)))
                .thenReturn(List.of(
                        new TelemetryRecord("vending-02", 50.0, 42.0, 14.0, 40.0, t0.plusSeconds(3600)),
                        new TelemetryRecord("vending-02", 60.0, 42.0, 14.0, 0.0, t0)
                ));
        when(telemetryRepo.countByDeviceIdAndBufferedTrue("vending-02")).thenReturn(0L);

        DeviceAnalyticsDto lockedResult = analyticsService.computeForDevice(lockedDevice);
        assertThat(lockedResult.estimatedHoursRemaining()).isNull();
        assertThat(lockedResult.dailyRevenueUzs()).isEqualTo(20_000L);

        lockedDevice.setLocked(false);
        lockedDevice.setStatus("OFFLINE");
        DeviceAnalyticsDto offlineResult = analyticsService.computeForDevice(lockedDevice);
        assertThat(offlineResult.estimatedHoursRemaining()).isNull();
    }

    @Test
    void handlesEmptyHistorySingleSampleAndRefillOnlyWithoutErrors() {
        Device device = new Device("vending-03", "Mirzo Ulug'bek / TTPU");
        device.setStatus("ONLINE");
        device.setLocked(false);
        device.setWaterLevel(100.0);
        device.setLitersSold(0.0);

        when(telemetryRepo.countByDeviceIdAndBufferedTrue("vending-03")).thenReturn(0L);

        // 1. Empty telemetry history
        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-03"), any(Pageable.class)))
                .thenReturn(List.of());
        DeviceAnalyticsDto emptyRes = analyticsService.computeForDevice(device);
        assertThat(emptyRes.estimatedHoursRemaining()).isNull();
        assertThat(emptyRes.consumptionRateLitersPerHour()).isNull();
        assertThat(emptyRes.dailyRevenueUzs()).isEqualTo(0L);

        // 2. Only a refill jump (10% -> 100%)
        Instant t0 = Instant.parse("2026-11-28T09:00:00Z");
        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-03"), any(Pageable.class)))
                .thenReturn(List.of(
                        new TelemetryRecord("vending-03", 100.0, 40.0, 14.0, 50.0, t0.plusSeconds(30)),
                        new TelemetryRecord("vending-03", 10.0, 40.0, 14.0, 50.0, t0)
                ));
        DeviceAnalyticsDto refillOnly = analyticsService.computeForDevice(device);
        assertThat(refillOnly.estimatedHoursRemaining()).isNull();
        assertThat(refillOnly.consumptionRatePctPerHour()).isNull();
    }

    @Test
    void derivesLitersRateFromWaterDropForEsp32AndReturnsZeroHoursWhenEmpty() {
        Device esp32 = new Device("vending-04", "Amir Temur Square (ESP32)");
        esp32.setStatus("ONLINE");
        esp32.setLocked(false);
        esp32.setWaterLevel(50.0);
        esp32.setLitersSold(0.0);

        Instant t0 = Instant.parse("2026-11-28T10:00:00Z");
        when(telemetryRepo.countByDeviceIdAndBufferedTrue("vending-04")).thenReturn(0L);
        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-04"), any(Pageable.class)))
                .thenReturn(List.of(
                        new TelemetryRecord("vending-04", 50.0, 44.0, 14.2, 0.0, t0.plusSeconds(1800)),
                        new TelemetryRecord("vending-04", 60.0, 44.0, 14.2, 0.0, t0)
                ));

        DeviceAnalyticsDto espResult = analyticsService.computeForDevice(esp32);
        // 10% drop in 0.5h = 20%/h = 100 L/h on 500L tank -> 50% / 20%/h = 2.5 hours remaining
        assertThat(espResult.consumptionRatePctPerHour()).isCloseTo(20.0, within(0.01));
        assertThat(espResult.consumptionRateLitersPerHour()).isCloseTo(100.0, within(0.01));
        assertThat(espResult.estimatedHoursRemaining()).isCloseTo(2.5, within(0.01));

        // Empty tank returns 0.0 hours remaining instead of null
        esp32.setWaterLevel(0.0);
        when(telemetryRepo.findByDeviceIdOrderByTimestampDesc(eq("vending-04"), any(Pageable.class)))
                .thenReturn(List.of(
                        new TelemetryRecord("vending-04", 0.0, 44.0, 14.2, 0.0, t0.plusSeconds(10)),
                        new TelemetryRecord("vending-04", 0.0, 44.0, 14.2, 0.0, t0)
                ));
        DeviceAnalyticsDto emptyTank = analyticsService.computeForDevice(esp32);
        assertThat(emptyTank.estimatedHoursRemaining()).isEqualTo(0.0);
    }
}
