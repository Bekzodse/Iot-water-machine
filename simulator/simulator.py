"""Virtual Smart Water Vending Machine Simulator.

Features:
- Periodic telemetry publishing over MQTT (paho-mqtt v2 Callback API) with LWT & retained status.
- Closed-loop control: publishes command ACKs to `vending/{device_id}/ack` with the exact `command_id`.
- Store-and-Forward offline buffering: persists unsent telemetry in a local SQLite database
  (up to 200 records, WAL mode) during broker disconnects and flushes chronologically with
  `"buffered": true` upon reconnect, deleting each row ONLY after QoS 1 PUBACK confirmation.
- Fault injection commands: `SIMULATE_TDS_SPIKE`, `SIMULATE_SENSOR_FAULT`, `SIMULATE_DROP`.
"""

from __future__ import annotations

import json
import logging
import os
import random
import signal
import sqlite3
import sys
import threading
import time
import uuid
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


def _get_optional_float_env(name: str) -> float | None:
    raw = os.getenv(name)
    if raw is None or not raw.strip():
        return None
    try:
        return float(raw.strip())
    except ValueError:
        return None


def _get_int_env(name: str, default: int, min_val: int = 1) -> int:
    raw = os.getenv(name)
    try:
        value = int(raw) if raw is not None else default
    except ValueError:
        value = default
    return max(min_val, value)


def _utc_now_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class SqliteTelemetryBuffer:
    """Thread-safe local SQLite Store-and-Forward buffer with WAL durability and FIFO cap."""

    def __init__(self, db_path: str, max_records: int = 200) -> None:
        self.db_path = db_path
        self.max_records = max_records
        self._lock = threading.Lock()
        self._closed = False
        self._conn = sqlite3.connect(self.db_path, check_same_thread=False)
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL")
            self._conn.execute("PRAGMA synchronous=NORMAL")
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS buffered_telemetry (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    payload TEXT NOT NULL,
                    created_at TEXT NOT NULL
                )
                """
            )
            self._conn.commit()

    def enqueue(self, payload: dict[str, Any]) -> int:
        """Persist a telemetry payload locally and enforce max_records cap. Returns current count."""
        encoded = json.dumps(payload)
        created_at = str(payload.get("timestamp") or _utc_now_iso())
        with self._lock:
            if self._closed:
                return 0
            self._conn.execute(
                "INSERT INTO buffered_telemetry (payload, created_at) VALUES (?, ?)",
                (encoded, created_at),
            )
            count = self._conn.execute("SELECT COUNT(*) FROM buffered_telemetry").fetchone()[0]
            if count > self.max_records:
                excess = count - self.max_records
                self._conn.execute(
                    """
                    DELETE FROM buffered_telemetry
                    WHERE id IN (
                        SELECT id FROM buffered_telemetry ORDER BY id ASC LIMIT ?
                    )
                    """,
                    (excess,),
                )
                count = self.max_records
            self._conn.commit()
            return int(count)

    def fetch_all(self) -> list[tuple[int, dict[str, Any]]]:
        """Return all buffered rows in strict chronological order (oldest first)."""
        with self._lock:
            if self._closed:
                return []
            rows = self._conn.execute(
                "SELECT id, payload FROM buffered_telemetry ORDER BY id ASC"
            ).fetchall()
        result: list[tuple[int, dict[str, Any]]] = []
        for row_id, raw_payload in rows:
            try:
                result.append((int(row_id), json.loads(raw_payload)))
            except json.JSONDecodeError:
                self.delete(int(row_id))
        return result

    def delete(self, row_id: int) -> None:
        with self._lock:
            if self._closed:
                return
            self._conn.execute("DELETE FROM buffered_telemetry WHERE id = ?", (row_id,))
            self._conn.commit()

    def count(self) -> int:
        with self._lock:
            if self._closed:
                return 0
            return int(self._conn.execute("SELECT COUNT(*) FROM buffered_telemetry").fetchone()[0])

    def close(self) -> None:
        with self._lock:
            if not self._closed:
                self._closed = True
                self._conn.close()


class WaterVendingSimulator:
    """Simulates a single hardware-less smart water vending kiosk."""

    TANK_CAPACITY_LITERS = 500.0
    MIN_PURCHASE_PCT = 0.15
    MAX_PURCHASE_PCT = 0.45
    PURCHASE_PROBABILITY = 0.45

    TDS_MIN = 35.0
    TDS_MAX = 55.0
    TDS_SPIKE_PROBABILITY = 0.002
    TDS_RARE_SPIKE_MIN = 310.0
    TDS_RARE_SPIKE_MAX = 390.0
    TDS_INJECTED_SPIKE_MIN = 120.0
    TDS_INJECTED_SPIKE_MAX = 150.0
    TDS_INJECTED_CYCLES = 3

    TEMP_MIN = 12.0
    TEMP_MAX = 16.0
    SENSOR_FAULT_TEMP = -99.0
    SENSOR_FAULT_CYCLES = 2

    REBOOT_DURATION_SEC = 5.0
    DROP_DURATION_SEC = 20.0

    def __init__(
        self,
        device_id: str,
        location: str,
        mqtt_host: str,
        mqtt_port: int,
        initial_water_level: float,
        telemetry_interval_sec: int = 5,
        keepalive_sec: int = 15,
        buffer_db_path: str | None = None,
        max_buffer_records: int = 200,
        mqtt_username: str | None = None,
        mqtt_password: str | None = None,
        latitude: float | None = None,
        longitude: float | None = None,
    ) -> None:
        self.device_id = device_id
        self.location = location
        self.mqtt_host = mqtt_host
        self.mqtt_port = mqtt_port
        self.mqtt_username = (mqtt_username or "").strip() or None
        self.mqtt_password = mqtt_password if mqtt_password is not None else ""
        self.latitude = latitude
        self.longitude = longitude
        self.telemetry_interval_sec = telemetry_interval_sec
        self.keepalive_sec = keepalive_sec

        # Allow demo tuning via env vars while maintaining sensible realistic defaults
        self.purchase_probability = _get_float_env("PURCHASE_PROBABILITY", self.PURCHASE_PROBABILITY, 0.0, 1.0)
        self.min_purchase_pct = _get_float_env("MIN_PURCHASE_PCT", self.MIN_PURCHASE_PCT, 0.01, 10.0)
        self.max_purchase_pct = _get_float_env(
            "MAX_PURCHASE_PCT", max(self.min_purchase_pct, self.MAX_PURCHASE_PCT), self.min_purchase_pct, 10.0
        )
        self.tds_spike_probability = _get_float_env("TDS_SPIKE_PROBABILITY", self.TDS_SPIKE_PROBABILITY, 0.0, 1.0)

        self.logger = logging.getLogger(f"simulator.{self.device_id}")

        # MQTT topics following MQTT_CONTRACT.md
        self.telemetry_topic = f"vending/{self.device_id}/telemetry"
        self.status_topic = f"vending/{self.device_id}/status"
        self.command_topic = f"vending/{self.device_id}/command"
        self.ack_topic = f"vending/{self.device_id}/ack"

        # Local SQLite store-and-forward offline buffer
        resolved_db_path = buffer_db_path or f"/tmp/telemetry_buffer_{self.device_id}.db"
        self.buffer = SqliteTelemetryBuffer(resolved_db_path, max_records=max_buffer_records)

        # Simulated device state (protected by _state_lock)
        self._state_lock = threading.Lock()
        self._publish_lock = threading.Lock()
        self.water_level: float = round(max(0.0, min(100.0, initial_water_level)), 2)
        self.tds: float = round(random.uniform(self.TDS_MIN, self.TDS_MAX), 2)
        self._baseline_tds: float = self.tds
        self.temperature: float = round(random.uniform(self.TEMP_MIN, self.TEMP_MAX), 2)
        self._baseline_temp: float = self.temperature
        self.liters_sold: float = 0.0
        self.locked: bool = False
        self.sensor_error: bool = False
        self.boot_time: float = time.monotonic()
        self.rebooting: bool = False
        self.network_dropped: bool = False
        self._flush_active: bool = False

        # Fault-injection counters
        self.tds_spike_cycles_remaining: int = 0
        self.sensor_fault_cycles_remaining: int = 0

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

        if self.mqtt_username:
            self.client.username_pw_set(self.mqtt_username, self.mqtt_password)
            self.logger.info("Configured MQTT authentication as user '%s'", self.mqtt_username)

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

            # Spawn a single flush worker if offline records exist
            self._maybe_start_flush()
        else:
            self.logger.error("Failed to connect to MQTT broker, reason_code=%s", reason_code)

    def _maybe_start_flush(self) -> None:
        if self.buffer.count() <= 0:
            return
        with self._state_lock:
            if self._flush_active:
                return
            self._flush_active = True
        threading.Thread(
            target=self.flush_buffer,
            name=f"flush-{self.device_id}",
            daemon=True,
        ).start()

    def _on_disconnect(
        self,
        client: mqtt.Client,
        userdata: Any,
        disconnect_flags: mqtt.DisconnectFlags,
        reason_code: mqtt.ReasonCode,
        properties: mqtt.Properties | None,
    ) -> None:
        self._connected_event.clear()
        with self._state_lock:
            is_simulated_drop = self.network_dropped
        if is_simulated_drop:
            self.logger.warning("Simulated network disconnect active — buffering telemetry locally")
        elif not self._shutdown_event.is_set():
            self.logger.warning(
                "Unexpectedly disconnected from MQTT broker (reason_code=%s); buffering locally until reconnect",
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

        command_id = str(data.get("command_id") or uuid.uuid4()).strip()
        action = data["action"].strip().upper()
        self._handle_command(command_id, action)

    # ------------------------------------------------------------------
    # Command Handling & Closed-Loop ACK
    # ------------------------------------------------------------------
    def _publish_ack(
        self,
        command_id: str,
        action: str,
        status: str,
        message: str,
    ) -> mqtt.MQTTMessageInfo:
        ack_payload = {
            "command_id": command_id,
            "device_id": self.device_id,
            "action": action,
            "status": status,
            "message": message,
            "timestamp": _utc_now_iso(),
        }
        info = self.client.publish(
            self.ack_topic,
            payload=json.dumps(ack_payload),
            qos=1,
            retain=False,
        )
        self.logger.info(
            "Published ACK -> %s: command_id=%s action=%s status=%s (%s)",
            self.ack_topic,
            command_id,
            action,
            status,
            message,
        )
        return info

    def _schedule_telemetry_publish(self) -> None:
        """Dispatch immediate telemetry off Paho's network thread to avoid lock deadlock during flush."""
        threading.Thread(
            target=self.publish_telemetry,
            name=f"cmd-pub-{self.device_id}",
            daemon=True,
        ).start()

    def _handle_command(self, command_id: str, action: str) -> None:
        if action == "LOCK":
            with self._state_lock:
                self.locked = True
                is_rebooting = self.rebooting
            self.logger.info("Device LOCKED — dispensing stopped")
            self._publish_ack(command_id, action, "EXECUTED", "Device locked; dispensing stopped")
            if not is_rebooting:
                self._schedule_telemetry_publish()

        elif action == "UNLOCK":
            with self._state_lock:
                self.locked = False
                is_rebooting = self.rebooting
            self.logger.info("Device UNLOCKED — dispensing resumed")
            self._publish_ack(command_id, action, "EXECUTED", "Device unlocked; dispensing resumed")
            if not is_rebooting:
                self._schedule_telemetry_publish()

        elif action == "REFILL":
            with self._state_lock:
                self.water_level = 100.0
                is_rebooting = self.rebooting
            self.logger.info("Tank REFILLED — water_level reset to 100.0%")
            self._publish_ack(command_id, action, "EXECUTED", "Tank refilled to 100.0%")
            if not is_rebooting:
                self._schedule_telemetry_publish()

        elif action == "REBOOT":
            with self._state_lock:
                if self.rebooting:
                    self.logger.info("Reboot already in progress; ignoring duplicate REBOOT command")
                    self._publish_ack(command_id, action, "FAILED", "Reboot already in progress")
                    return
                self.rebooting = True
            ack_info = self._publish_ack(
                command_id,
                action,
                "EXECUTED",
                f"Reboot initiated; device pausing telemetry for {int(self.REBOOT_DURATION_SEC)}s",
            )
            threading.Thread(
                target=self._perform_reboot,
                args=(ack_info,),
                name=f"reboot-{self.device_id}",
                daemon=True,
            ).start()

        elif action == "SIMULATE_TDS_SPIKE":
            with self._state_lock:
                self.tds_spike_cycles_remaining = self.TDS_INJECTED_CYCLES
            self.logger.warning(
                "Fault injected: SIMULATE_TDS_SPIKE (120-150 ppm for next %d cycles)",
                self.TDS_INJECTED_CYCLES,
            )
            self._publish_ack(
                command_id,
                action,
                "EXECUTED",
                f"TDS spike (120-150 ppm) scheduled for next {self.TDS_INJECTED_CYCLES} cycles",
            )

        elif action == "SIMULATE_SENSOR_FAULT":
            with self._state_lock:
                self.sensor_fault_cycles_remaining = self.SENSOR_FAULT_CYCLES
            self.logger.warning(
                "Fault injected: SIMULATE_SENSOR_FAULT (sensor_error=true, temp=-99C for next %d cycles)",
                self.SENSOR_FAULT_CYCLES,
            )
            self._publish_ack(
                command_id,
                action,
                "EXECUTED",
                f"Sensor fault scheduled for next {self.SENSOR_FAULT_CYCLES} cycles",
            )

        elif action == "SIMULATE_DROP":
            with self._state_lock:
                if self.network_dropped:
                    self._publish_ack(command_id, action, "FAILED", "Simulated network drop already in progress")
                    return
                self.network_dropped = True
            ack_info = self._publish_ack(
                command_id,
                action,
                "EXECUTED",
                f"Simulating {int(self.DROP_DURATION_SEC)}s network disconnect with local SQLite buffering",
            )
            threading.Thread(
                target=self._perform_network_drop,
                args=(ack_info,),
                name=f"drop-{self.device_id}",
                daemon=True,
            ).start()

        else:
            self.logger.warning("Ignoring unknown command action: %s", action)
            self._publish_ack(command_id, action, "FAILED", f"Unknown action: {action}")

    def _perform_reboot(self, ack_info: mqtt.MQTTMessageInfo | None = None) -> None:
        if ack_info is not None:
            try:
                ack_info.wait_for_publish(timeout=2.0)
            except Exception:
                pass

        self.logger.info("Reboot initiated — publishing OFFLINE and pausing telemetry for %.0fs", self.REBOOT_DURATION_SEC)
        self._publish_status("OFFLINE")

        if self._shutdown_event.wait(self.REBOOT_DURATION_SEC):
            return

        with self._state_lock:
            self.boot_time = time.monotonic()
            self.rebooting = False

        self._publish_status("ONLINE")
        self.logger.info("Reboot complete — uptime_sec reset to 0, publishing ONLINE")
        self.publish_telemetry()

    def _perform_network_drop(self, ack_info: mqtt.MQTTMessageInfo | None = None) -> None:
        if ack_info is not None:
            try:
                ack_info.wait_for_publish(timeout=2.0)
            except Exception:
                pass

        self.logger.warning(
            "Simulating %.0fs network disconnect — telemetry will buffer to SQLite locally",
            self.DROP_DURATION_SEC,
        )
        try:
            status_info = self._publish_status("OFFLINE")
            status_info.wait_for_publish(timeout=1.5)
        except Exception:
            pass

        self._connected_event.clear()
        try:
            self.client.disconnect()
            self.client.loop_stop()
        except Exception as exc:
            self.logger.debug("Disconnect during SIMULATE_DROP: %s", exc)

        if self._shutdown_event.wait(self.DROP_DURATION_SEC):
            return

        with self._state_lock:
            self.network_dropped = False

        self.logger.info("Simulated network drop ended — reconnecting to MQTT broker and flushing buffer")
        self._connect_with_retry()
        if not self._shutdown_event.is_set():
            self.client.loop_start()

    # ------------------------------------------------------------------
    # Sensor & Dispensing Simulation
    # ------------------------------------------------------------------
    def simulate_step(self) -> None:
        """Advance simulated water dispensing, sensor readings, and active fault injections by one tick."""
        with self._state_lock:
            if self.rebooting:
                return

            # Simulate realistic intermittent customer water purchases when unlocked and tank has water
            if not self.locked and self.water_level > 0.0 and random.random() < self.purchase_probability:
                purchase_pct = round(random.uniform(self.min_purchase_pct, self.max_purchase_pct), 2)
                actual_drop_pct = round(min(self.water_level, purchase_pct), 2)
                liters_dispensed = (actual_drop_pct / 100.0) * self.TANK_CAPACITY_LITERS

                self.water_level = round(max(0.0, self.water_level - actual_drop_pct), 2)
                self.liters_sold = round(self.liters_sold + liters_dispensed, 2)

            # Simulate TDS: injected spike takes precedence for 3 cycles, otherwise normal [35, 55] + rare spike
            self._baseline_tds = max(
                self.TDS_MIN,
                min(self.TDS_MAX, self._baseline_tds + random.uniform(-1.5, 1.5)),
            )
            if self.tds_spike_cycles_remaining > 0:
                self.tds = round(random.uniform(self.TDS_INJECTED_SPIKE_MIN, self.TDS_INJECTED_SPIKE_MAX), 2)
                self.tds_spike_cycles_remaining -= 1
                self.logger.warning(
                    "Injected TDS spike active: %.2f ppm (%d cycle(s) left)",
                    self.tds,
                    self.tds_spike_cycles_remaining,
                )
            elif self.tds_spike_probability > 0.0 and random.random() < self.tds_spike_probability:
                self.tds = round(random.uniform(self.TDS_RARE_SPIKE_MIN, self.TDS_RARE_SPIKE_MAX), 2)
                self.logger.warning("Simulated rare TDS spike: %.2f ppm", self.tds)
            else:
                self.tds = round(self._baseline_tds, 2)

            # Simulate temperature & sensor fault injection
            self._baseline_temp = max(
                self.TEMP_MIN,
                min(self.TEMP_MAX, self._baseline_temp + random.uniform(-0.3, 0.3)),
            )
            if self.sensor_fault_cycles_remaining > 0:
                self.sensor_error = True
                self.temperature = self.SENSOR_FAULT_TEMP
                self.sensor_fault_cycles_remaining -= 1
                self.logger.warning(
                    "Injected SENSOR_FAULT active: temp=%.1fC, sensor_error=True (%d cycle(s) left)",
                    self.temperature,
                    self.sensor_fault_cycles_remaining,
                )
            else:
                self.sensor_error = False
                self.temperature = round(self._baseline_temp, 2)

    def build_telemetry_payload(self, buffered: bool = False) -> dict[str, Any]:
        """Build the MQTT telemetry JSON payload matching MQTT_CONTRACT.md."""
        with self._state_lock:
            uptime_sec = int(max(0.0, time.monotonic() - self.boot_time))
            payload: dict[str, Any] = {
                "device_id": self.device_id,
                "water_level": self.water_level,
                "tds": self.tds,
                "temperature": self.temperature,
                "liters_sold": self.liters_sold,
                "locked": self.locked,
                "uptime_sec": uptime_sec,
                "timestamp": _utc_now_iso(),
                "sensor_error": self.sensor_error,
                "buffered": buffered,
            }
            if self.latitude is not None and self.longitude is not None:
                payload["lat"] = self.latitude
                payload["lng"] = self.longitude
            return payload

    # ------------------------------------------------------------------
    # MQTT Publishing & Store-and-Forward Flush
    # ------------------------------------------------------------------
    def _publish_status(self, status: str) -> mqtt.MQTTMessageInfo:
        info = self.client.publish(self.status_topic, payload=status, qos=1, retain=True)
        self.logger.info("Published status -> %s: %s (retain=True)", self.status_topic, status)
        return info

    def flush_buffer(self) -> int:
        """Flush locally buffered telemetry payloads in chronological order with buffered=True."""
        flushed = 0
        try:
            with self._publish_lock:
                while True:
                    records = self.buffer.fetch_all()
                    if not records:
                        break

                    self.logger.info(
                        "Flushing %d buffered telemetry record(s) in chronological order...",
                        len(records),
                    )
                    interrupted = False
                    for row_id, payload in records:
                        if not self._connected_event.is_set() or self._shutdown_event.is_set():
                            self.logger.warning(
                                "Connection interrupted during buffer flush (%d flushed so far)",
                                flushed,
                            )
                            interrupted = True
                            break

                        payload["buffered"] = True
                        info = self.client.publish(
                            self.telemetry_topic,
                            payload=json.dumps(payload),
                            qos=1,
                            retain=False,
                        )
                        if info.rc != mqtt.MQTT_ERR_SUCCESS:
                            self.logger.warning("Failed to queue buffered row %d (rc=%s)", row_id, info.rc)
                            interrupted = True
                            break

                        try:
                            info.wait_for_publish(timeout=3.0)
                        except Exception as exc:
                            self.logger.warning("PUBACK error for buffered row %d: %s", row_id, exc)
                            interrupted = True
                            break

                        # Delete row ONLY after QoS 1 PUBACK is confirmed
                        if not info.is_published():
                            self.logger.warning(
                                "Timed out waiting for QoS 1 PUBACK on buffered row %d — retaining in SQLite",
                                row_id,
                            )
                            interrupted = True
                            break

                        self.buffer.delete(row_id)
                        flushed += 1
                        self.logger.info(
                            "Flushed buffered telemetry [%s] -> water=%.2f%% tds=%.2fppm temp=%.2fC",
                            payload.get("timestamp"),
                            payload.get("water_level", 0.0),
                            payload.get("tds", 0.0),
                            payload.get("temperature", 0.0),
                        )

                    if interrupted:
                        break

                if flushed > 0:
                    self.logger.info("Completed Store-and-Forward flush: %d record(s) delivered", flushed)
        finally:
            with self._state_lock:
                self._flush_active = False
        return flushed

    def publish_telemetry(self) -> None:
        payload = self.build_telemetry_payload(buffered=False)

        with self._publish_lock:
            with self._state_lock:
                is_dropped = self.network_dropped
                is_flushing = self._flush_active

            if not self._connected_event.is_set() or is_dropped or is_flushing:
                count = self.buffer.enqueue(payload)
                self.logger.info(
                    "Broker disconnected/flushing — buffered telemetry locally (%d/%d stored, water=%.2f%%)",
                    count,
                    self.buffer.max_records,
                    payload["water_level"],
                )
                return

            # If any stranded buffered rows exist while connected, enqueue and trigger ordered flush
            if self.buffer.count() > 0:
                self.buffer.enqueue(payload)
                self._maybe_start_flush()
                return

            info = self.client.publish(
                self.telemetry_topic,
                payload=json.dumps(payload),
                qos=1,
                retain=False,
            )
            if info.rc == mqtt.MQTT_ERR_SUCCESS:
                self.logger.info(
                    "Published telemetry -> water=%.2f%% tds=%.2fppm temp=%.2fC sold=%.2fL locked=%s sensor_error=%s uptime=%ds",
                    payload["water_level"],
                    payload["tds"],
                    payload["temperature"],
                    payload["liters_sold"],
                    payload["locked"],
                    payload["sensor_error"],
                    payload["uptime_sec"],
                )
            else:
                count = self.buffer.enqueue(payload)
                self.logger.warning(
                    "Publish failed (rc=%s) — buffered telemetry locally (%d/%d stored)",
                    info.rc,
                    count,
                    self.buffer.max_records,
                )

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
            except Exception as exc:
                self.logger.warning("MQTT broker unreachable (%s); retrying in 2s...", exc)
                self._shutdown_event.wait(2.0)

    def stop(self) -> None:
        if not self._shutdown_event.is_set():
            self.logger.info("Shutdown requested for %s", self.device_id)
            self._shutdown_event.set()

    def run(self) -> None:
        self._connect_with_retry()
        if self._shutdown_event.is_set():
            self.buffer.close()
            return

        self.client.loop_start()

        try:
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
                except Exception as exc:
                    self.logger.debug("Could not publish graceful OFFLINE status: %s", exc)
            try:
                self.client.disconnect()
                self.client.loop_stop()
            except Exception:
                pass
            self.buffer.close()
            self.logger.info("Simulator %s stopped cleanly", self.device_id)


def main() -> None:
    device_id = os.getenv("DEVICE_ID", "vending-01").strip()
    location = os.getenv("LOCATION", "Main Campus").strip()
    mqtt_host = os.getenv("MQTT_HOST", "mosquitto").strip()
    mqtt_port = _get_int_env("MQTT_PORT", 1883, min_val=1)
    mqtt_username = os.getenv("MQTT_USERNAME", device_id).strip()
    mqtt_password = os.getenv("MQTT_PASSWORD", "")
    initial_water_level = _get_float_env("INITIAL_WATER_LEVEL", 100.0, min_val=0.0, max_val=100.0)
    telemetry_interval = _get_int_env("TELEMETRY_INTERVAL_SEC", 5, min_val=1)
    keepalive_sec = _get_int_env("MQTT_KEEPALIVE_SEC", 15, min_val=5)
    max_buffer_records = _get_int_env("MAX_BUFFER_RECORDS", 200, min_val=10)
    buffer_db_path = os.getenv("BUFFER_DB_PATH")
    latitude = _get_optional_float_env("DEVICE_LAT")
    longitude = _get_optional_float_env("DEVICE_LNG")

    simulator = WaterVendingSimulator(
        device_id=device_id,
        location=location,
        mqtt_host=mqtt_host,
        mqtt_port=mqtt_port,
        initial_water_level=initial_water_level,
        telemetry_interval_sec=telemetry_interval,
        keepalive_sec=keepalive_sec,
        buffer_db_path=buffer_db_path,
        max_buffer_records=max_buffer_records,
        mqtt_username=mqtt_username,
        mqtt_password=mqtt_password,
        latitude=latitude,
        longitude=longitude,
    )

    def _signal_handler(signum: int, _frame: Any) -> None:
        simulator.logger.info("Received signal %s; initiating graceful shutdown", signum)
        simulator.stop()

    signal.signal(signal.SIGINT, _signal_handler)
    signal.signal(signal.SIGTERM, _signal_handler)

    try:
        simulator.run()
    except KeyboardInterrupt:
        simulator.stop()
        sys.exit(0)


if __name__ == "__main__":
    main()
