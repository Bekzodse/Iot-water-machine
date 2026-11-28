"""Virtual Smart Water Vending Machine Simulator.

Publishes periodic telemetry and retained ONLINE/OFFLINE status (with LWT)
over MQTT, and executes remote commands (LOCK, UNLOCK, REFILL, REBOOT).
"""

from __future__ import annotations

import json
import logging
import os
import random
import signal
import sys
import threading
import time
from datetime import datetime, timezone
from typing import Any

import paho.mqtt.client as mqtt

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s [%(levelname)s] %(name)s - %(message)s",
)


def _get_float_env(name: str, default: float, min_val: float | None = None, max_val: float | None = None) -> float:
    raw = os.getenv(name)
    try:
        value = float(raw) if raw is not None else default
    except ValueError:
        value = default
    if min_val is not None:
        value = max(min_val, value)
    if max_val is not None:
        value = min(max_val, value)
    return value


def _get_int_env(name: str, default: int, min_val: int = 1) -> int:
    raw = os.getenv(name)
    try:
        value = int(raw) if raw is not None else default
    except ValueError:
        value = default
    return max(min_val, value)


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class WaterVendingSimulator:
    """Simulates a single hardware-less smart water vending kiosk."""

    TANK_CAPACITY_LITERS = 500.0
    MIN_PURCHASE_PCT = 0.5
    MAX_PURCHASE_PCT = 2.5

    TDS_MIN = 35.0
    TDS_MAX = 55.0
    TDS_SPIKE_PROBABILITY = 0.03
    TDS_SPIKE_MIN = 310.0
    TDS_SPIKE_MAX = 390.0

    TEMP_MIN = 12.0
    TEMP_MAX = 16.0

    REBOOT_DURATION_SEC = 5.0

    def __init__(
        self,
        device_id: str,
        location: str,
        mqtt_host: str,
        mqtt_port: int,
        initial_water_level: float,
        telemetry_interval_sec: int = 5,
        keepalive_sec: int = 15,
    ) -> None:
        self.device_id = device_id
        self.location = location
        self.mqtt_host = mqtt_host
        self.mqtt_port = mqtt_port
        self.telemetry_interval_sec = telemetry_interval_sec
        self.keepalive_sec = keepalive_sec

        self.logger = logging.getLogger(f"simulator.{self.device_id}")

        # MQTT topics following MQTT_CONTRACT.md
        self.telemetry_topic = f"vending/{self.device_id}/telemetry"
        self.status_topic = f"vending/{self.device_id}/status"
        self.command_topic = f"vending/{self.device_id}/command"

        # Simulated device state (protected by _state_lock)
        self._state_lock = threading.Lock()
        self.water_level: float = round(max(0.0, min(100.0, initial_water_level)), 2)
        self.tds: float = round(random.uniform(self.TDS_MIN, self.TDS_MAX), 2)
        self._baseline_tds: float = self.tds
        self.temperature: float = round(random.uniform(self.TEMP_MIN, self.TEMP_MAX), 2)
        self.liters_sold: float = 0.0
        self.locked: bool = False
        self.boot_time: float = time.monotonic()
        self.rebooting: bool = False

        self._shutdown_event = threading.Event()
        self._connected_event = threading.Event()

        # Initialize paho-mqtt client using v2 Callback API
        self.client = mqtt.Client(
            callback_api_version=mqtt.CallbackAPIVersion.VERSION2,
            client_id=f"sim-{self.device_id}",
            protocol=mqtt.MQTTv311,
        )
        self.client.on_connect = self._on_connect
        self.client.on_disconnect = self._on_disconnect
        self.client.on_message = self._on_message
        self.client.reconnect_delay_set(min_delay=1, max_delay=30)

        # Configure Last Will and Testament (LWT) before connecting
        self.client.will_set(
            topic=self.status_topic,
            payload="OFFLINE",
            qos=1,
            retain=True,
        )

    # ------------------------------------------------------------------
    # MQTT Callbacks (paho-mqtt v2 API)
    # ------------------------------------------------------------------
    def _on_connect(
        self,
        client: mqtt.Client,
        userdata: Any,
        flags: mqtt.ConnectFlags,
        reason_code: mqtt.ReasonCode,
        properties: mqtt.Properties | None,
    ) -> None:
        if reason_code == 0:
            self.logger.info(
                "Connected to MQTT broker %s:%s (location=%s)",
                self.mqtt_host,
                self.mqtt_port,
                self.location,
            )
            self._connected_event.set()

            client.subscribe(self.command_topic, qos=1)
            self.logger.info("Subscribed to command topic: %s", self.command_topic)

            with self._state_lock:
                is_rebooting = self.rebooting

            if not is_rebooting:
                self._publish_status("ONLINE")
        else:
            self.logger.error("Failed to connect to MQTT broker, reason_code=%s", reason_code)

    def _on_disconnect(
        self,
        client: mqtt.Client,
        userdata: Any,
        disconnect_flags: mqtt.DisconnectFlags,
        reason_code: mqtt.ReasonCode,
        properties: mqtt.Properties | None,
    ) -> None:
        self._connected_event.clear()
        if not self._shutdown_event.is_set():
            self.logger.warning(
                "Unexpectedly disconnected from MQTT broker (reason_code=%s); will reconnect automatically",
                reason_code,
            )
        else:
            self.logger.info("Disconnected from MQTT broker cleanly")

    def _on_message(
        self,
        client: mqtt.Client,
        userdata: Any,
        msg: mqtt.MQTTMessage,
    ) -> None:
        raw_payload = msg.payload.decode("utf-8", errors="replace").strip()
        self.logger.info("Received command on %s: %s", msg.topic, raw_payload)

        try:
            data = json.loads(raw_payload)
        except json.JSONDecodeError:
            self.logger.warning("Ignoring malformed JSON command: %s", raw_payload)
            return

        if not isinstance(data, dict) or not isinstance(data.get("action"), str):
            self.logger.warning("Ignoring invalid command structure: %s", data)
            return

        action = data["action"].strip().upper()
        self._handle_command(action)

    # ------------------------------------------------------------------
    # Command Handling
    # ------------------------------------------------------------------
    def _handle_command(self, action: str) -> None:
        if action == "LOCK":
            with self._state_lock:
                self.locked = True
                is_rebooting = self.rebooting
            self.logger.info("Device LOCKED — dispensing stopped")
            if not is_rebooting:
                self.publish_telemetry()

        elif action == "UNLOCK":
            with self._state_lock:
                self.locked = False
                is_rebooting = self.rebooting
            self.logger.info("Device UNLOCKED — dispensing resumed")
            if not is_rebooting:
                self.publish_telemetry()

        elif action == "REFILL":
            with self._state_lock:
                self.water_level = 100.0
                is_rebooting = self.rebooting
            self.logger.info("Tank REFILLED — water_level reset to 100.0%")
            if not is_rebooting:
                self.publish_telemetry()

        elif action == "REBOOT":
            with self._state_lock:
                if self.rebooting:
                    self.logger.info("Reboot already in progress; ignoring duplicate REBOOT command")
                    return
                self.rebooting = True
            # Run reboot sequence in a separate thread so the MQTT network loop is never blocked
            threading.Thread(
                target=self._perform_reboot,
                name=f"reboot-{self.device_id}",
                daemon=True,
            ).start()

        else:
            self.logger.warning("Ignoring unknown command action: %s", action)

    def _perform_reboot(self) -> None:
        self.logger.info("Reboot initiated — publishing OFFLINE and pausing telemetry for %.0fs", self.REBOOT_DURATION_SEC)
        self._publish_status("OFFLINE")

        # Interruptible wait so SIGTERM can still stop the container promptly
        if self._shutdown_event.wait(self.REBOOT_DURATION_SEC):
            return

        with self._state_lock:
            self.boot_time = time.monotonic()
            self.rebooting = False

        self._publish_status("ONLINE")
        self.logger.info("Reboot complete — uptime_sec reset to 0, publishing ONLINE")
        self.publish_telemetry()

    # ------------------------------------------------------------------
    # Sensor & Dispensing Simulation
    # ------------------------------------------------------------------
    def simulate_step(self) -> None:
        """Advance simulated water dispensing and sensor readings by one tick."""
        with self._state_lock:
            if self.rebooting:
                return

            # Simulate random water purchase when unlocked and tank is not empty
            if not self.locked and self.water_level > 0.0:
                purchase_pct = round(random.uniform(self.MIN_PURCHASE_PCT, self.MAX_PURCHASE_PCT), 2)
                actual_drop_pct = round(min(self.water_level, purchase_pct), 2)
                liters_dispensed = (actual_drop_pct / 100.0) * self.TANK_CAPACITY_LITERS

                self.water_level = round(max(0.0, self.water_level - actual_drop_pct), 2)
                self.liters_sold = round(self.liters_sold + liters_dispensed, 2)

            # Simulate TDS: smooth fluctuations in [35, 55] ppm with rare spike simulation
            self._baseline_tds = max(
                self.TDS_MIN,
                min(self.TDS_MAX, self._baseline_tds + random.uniform(-1.5, 1.5)),
            )
            if random.random() < self.TDS_SPIKE_PROBABILITY:
                self.tds = round(random.uniform(self.TDS_SPIKE_MIN, self.TDS_SPIKE_MAX), 2)
                self.logger.warning("Simulated rare TDS spike: %.2f ppm", self.tds)
            else:
                self.tds = round(self._baseline_tds, 2)

            # Simulate water temperature: smooth fluctuations in [12.0, 16.0] °C
            next_temp = self.temperature + random.uniform(-0.3, 0.3)
            self.temperature = round(max(self.TEMP_MIN, min(self.TEMP_MAX, next_temp)), 2)

    def build_telemetry_payload(self) -> dict[str, Any]:
        """Build the MQTT telemetry JSON payload matching MQTT_CONTRACT.md."""
        with self._state_lock:
            uptime_sec = int(max(0.0, time.monotonic() - self.boot_time))
            return {
                "device_id": self.device_id,
                "water_level": self.water_level,
                "tds": self.tds,
                "temperature": self.temperature,
                "liters_sold": self.liters_sold,
                "locked": self.locked,
                "uptime_sec": uptime_sec,
                "timestamp": _utc_now_iso(),
            }

    # ------------------------------------------------------------------
    # MQTT Publishing Helpers
    # ------------------------------------------------------------------
    def _publish_status(self, status: str) -> mqtt.MQTTMessageInfo:
        info = self.client.publish(self.status_topic, payload=status, qos=1, retain=True)
        self.logger.info("Published status -> %s: %s (retain=True)", self.status_topic, status)
        return info

    def publish_telemetry(self) -> None:
        if not self._connected_event.is_set():
            self.logger.debug("Skipping telemetry publish while disconnected")
            return

        payload = self.build_telemetry_payload()
        encoded = json.dumps(payload)
        info = self.client.publish(self.telemetry_topic, payload=encoded, qos=1, retain=False)
        if info.rc == mqtt.MQTT_ERR_SUCCESS:
            self.logger.info(
                "Published telemetry -> water=%.2f%% tds=%.2fppm temp=%.2fC sold=%.2fL locked=%s uptime=%ds",
                payload["water_level"],
                payload["tds"],
                payload["temperature"],
                payload["liters_sold"],
                payload["locked"],
                payload["uptime_sec"],
            )
        else:
            self.logger.warning("Failed to publish telemetry (rc=%s)", info.rc)

    # ------------------------------------------------------------------
    # Lifecycle
    # ------------------------------------------------------------------
    def _connect_with_retry(self) -> None:
        while not self._shutdown_event.is_set():
            try:
                self.logger.info(
                    "Connecting to MQTT broker at %s:%s (device_id=%s, location=%s, initial_water=%.1f%%)",
                    self.mqtt_host,
                    self.mqtt_port,
                    self.device_id,
                    self.location,
                    self.water_level,
                )
                self.client.connect(self.mqtt_host, self.mqtt_port, keepalive=self.keepalive_sec)
                return
            except OSError as exc:
                self.logger.warning("MQTT broker unreachable (%s); retrying in 2s...", exc)
                self._shutdown_event.wait(2.0)

    def stop(self) -> None:
        if not self._shutdown_event.is_set():
            self.logger.info("Shutdown requested for %s", self.device_id)
            self._shutdown_event.set()

    def run(self) -> None:
        self._connect_with_retry()
        if self._shutdown_event.is_set():
            return

        self.client.loop_start()

        try:
            # Wait briefly for initial CONNACK before publishing initial telemetry
            self._connected_event.wait(timeout=5.0)

            if not self._shutdown_event.is_set():
                self.publish_telemetry()

            while not self._shutdown_event.wait(self.telemetry_interval_sec):
                with self._state_lock:
                    is_rebooting = self.rebooting

                if not is_rebooting:
                    self.simulate_step()
                    self.publish_telemetry()
        finally:
            if self._connected_event.is_set():
                try:
                    info = self._publish_status("OFFLINE")
                    info.wait_for_publish(timeout=2.0)
                except Exception as exc:  # pragma: no cover - best-effort shutdown
                    self.logger.debug("Could not publish graceful OFFLINE status: %s", exc)
            self.client.disconnect()
            self.client.loop_stop()
            self.logger.info("Simulator %s stopped cleanly", self.device_id)


def main() -> None:
    device_id = os.getenv("DEVICE_ID", "vending-01").strip()
    location = os.getenv("LOCATION", "Main Campus").strip()
    mqtt_host = os.getenv("MQTT_HOST", "mosquitto").strip()
    mqtt_port = _get_int_env("MQTT_PORT", 1883, min_val=1)
    initial_water_level = _get_float_env("INITIAL_WATER_LEVEL", 100.0, min_val=0.0, max_val=100.0)
    telemetry_interval = _get_int_env("TELEMETRY_INTERVAL_SEC", 5, min_val=1)
    keepalive_sec = _get_int_env("MQTT_KEEPALIVE_SEC", 15, min_val=5)

    simulator = WaterVendingSimulator(
        device_id=device_id,
        location=location,
        mqtt_host=mqtt_host,
        mqtt_port=mqtt_port,
        initial_water_level=initial_water_level,
        telemetry_interval_sec=telemetry_interval,
        keepalive_sec=keepalive_sec,
    )

    def _handle_signal(signum: int, _frame: Any) -> None:
        simulator.logger.info("Received signal %s; shutting down...", signum)
        simulator.stop()

    signal.signal(signal.SIGTERM, _handle_signal)
    signal.signal(signal.SIGINT, _handle_signal)

    simulator.run()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
