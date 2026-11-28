package com.watervending.telemetry.config;

import java.util.Map;

/**
 * Default Tashkent geolocation metadata for known vending machine nodes.
 */
public final class DeviceCatalog {

    public record GeoPreset(String location, double latitude, double longitude) {
    }

    private static final GeoPreset DEFAULT_PRESET = new GeoPreset("Tashkent Campus Kiosk", 41.3111, 69.2797);

    private static final Map<String, GeoPreset> PRESETS = Map.of(
            "vending-01", new GeoPreset("Chilonzor", 41.2858, 69.2036),
            "vending-02", new GeoPreset("Yunusobod", 41.3672, 69.2869),
            "vending-03", new GeoPreset("Mirzo Ulug'bek / TTPU", 41.3455, 69.2070),
            "vending-04", new GeoPreset("Amir Temur Square (ESP32)", 41.3111, 69.2797)
    );

    private DeviceCatalog() {
    }

    public static GeoPreset forDevice(String deviceId) {
        if (deviceId == null) {
            return DEFAULT_PRESET;
        }
        return PRESETS.getOrDefault(deviceId.trim().toLowerCase(), DEFAULT_PRESET);
    }
}
