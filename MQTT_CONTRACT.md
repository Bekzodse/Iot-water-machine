# Smart Water Vending Telemetry System — MQTT Contract

This document defines the canonical MQTT messaging contract shared by all services in the **Smart Water Vending Telemetry System** monorepo:

- **Virtual Devices (`/simulator`)**: Python (`paho-mqtt`) containers simulating smart water vending kiosks with local SQLite Store-and-Forward buffering, closed-loop command ACKs, and fault injection.
- **Backend (`/backend`)**: Java 21 / Spring Boot service persisting telemetry, alerts, and command logs in PostgreSQL, dispatching UUID-tracked commands, processing ACKs, and streaming updates to the dashboard via WebSocket/STOMP.
- **Telegram Alert Bot (`/telegram-bot`)**: Python (`aiogram` v3 + `aiomqtt`) service sending real-time alerts and handling operator commands.
- **Dashboard (`/dashboard`)**: React + Vite + Tailwind CSS + Recharts frontend consuming REST & WebSocket/STOMP endpoints from the backend.

---

## 1. Broker & Connection Conventions

| Setting | Value |
| :--- | :--- |
| **Broker** | Eclipse Mosquitto 2.x |
| **Host (inside Docker network)** | `mosquitto` |
| **Host (from local machine)** | `localhost` |
| **Port** | `1883` (MQTT over TCP) |
| **Protocol Version** | MQTT v3.1.1 (compatible with v5.0) |
| **Authentication** | Required (`allow_anonymous false`, hashed `/mosquitto/config/passwd`) |
| **Authorization (ACL)** | Enforced via `/mosquitto/config/acl` (least-privilege per user & `%u` device isolation) |
| **Encoding** | UTF-8 |
| **Timestamp Format** | ISO-8601 UTC (`YYYY-MM-DDTHH:MM:SSZ`, e.g. `2026-11-28T10:30:00Z`) |

### Naming Conventions

- **`device_id`**: Lowercase alphanumeric slug with hyphens (regex: `^[a-z0-9-]+$`), e.g. `vending-01`, `vending-02`, `vending-03`. Must not contain `/`, `+`, `#`, or whitespace.
- **MQTT Client IDs**:
  - Simulators: `sim-{device_id}` (e.g., `sim-vending-01`)
  - Backend: `water-vending-backend`
  - Telegram Bot: `water-vending-telegram-bot`
- **Recommended Keepalive**: `15`–`30` seconds for devices so Last Will and Testament (LWT) triggers promptly after an unexpected disconnect or container crash.

---

## 2. Topic Overview

| Purpose | Topic Pattern | Publisher(s) | Subscriber(s) | QoS | Retain | LWT | Payload Type |
| :--- | :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| **Telemetry** | `vending/{device_id}/telemetry` | Simulator | Backend | `1` | `false` | No | JSON object |
| **Status** | `vending/{device_id}/status` | Simulator (and Broker on LWT) | Backend | `1` | `true` | Yes (`OFFLINE`) | Plain text (`ONLINE` / `OFFLINE`) |
| **Command** | `vending/{device_id}/command` | Backend | Simulator | `1` | `false` | No | JSON object |
| **Command ACK** | `vending/{device_id}/ack` | Simulator | Backend | `1` | `false` | No | JSON object |
| **Alert** | `vending/{device_id}/alert` | Backend | Telegram Bot | `1` | `false` | No | JSON object |

### Wildcard Subscriptions for Consumers

- Backend subscribes to:
  - `vending/+/telemetry` (QoS 1)
  - `vending/+/status` (QoS 1)
  - `vending/+/ack` (QoS 1)
- Telegram Bot subscribes to:
  - `vending/+/alert` (QoS 1)
- Each Simulator subscribes to its own command topic only:
  - `vending/{device_id}/command` (QoS 1)

---

## 3. Topic Specifications

### 3.1 Telemetry (with Store-and-Forward & Sensor Error Flags)

- **Topic**: `vending/{device_id}/telemetry`
- **QoS**: `1` (At least once)
- **Retain**: `false`
- **Publish Cadence**: Periodic (default every `5` seconds) and immediately after executing state-changing commands (`LOCK`, `UNLOCK`, `REFILL`).
- **Offline Buffering (Store-and-Forward)**: When disconnected from the MQTT broker, devices persist unsent telemetry locally (SQLite buffer, up to 200 records). Upon reconnect (`on_connect`), all buffered records are flushed in chronological order with `"buffered": true` before live streaming resumes.

#### Payload Schema (JSON)

| Field | Type | Required | Unit / Range | Description |
| :--- | :--- | :---: | :--- | :--- |
| `device_id` | `string` | Yes | `^[a-z0-9-]+$` | Unique kiosk identifier; must match `{device_id}` in the topic. |
| `water_level` | `number` (float) | Yes | `0.0` – `100.0` (`%`) | Remaining water tank level percentage. |
| `tds` | `number` (float) | Yes | `>= 0.0` (`ppm`) | Total Dissolved Solids water quality measurement. |
| `temperature` | `number` (float) | Yes | `-10.0` – `60.0` (`°C`) normal | Internal tank/chiller water temperature (values outside `-10..60` indicate sensor fault, e.g. `-99.0`). |
| `liters_sold` | `number` (float) | Yes | `>= 0.0` (`L`) | Cumulative total liters dispensed by the kiosk. |
| `locked` | `boolean` | Yes | `true` / `false` | Whether the kiosk dispenser is locked (`true`) or operational (`false`). |
| `uptime_sec` | `integer` | Yes | `>= 0` (`seconds`) | Elapsed seconds since the device booted or last rebooted. |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when the reading was recorded (preserved during offline buffering). |
| `sensor_error` | `boolean` | Optional | `true` / `false` | Defaults to `false`; `true` signals a hardware/sensor read fault. |
| `buffered` | `boolean` | Optional | `true` / `false` | Defaults to `false`; `true` indicates a replayed record flushed from offline local storage. |
| `lat` | `number` (float) | Optional | `-90.0` – `90.0` | GPS latitude (overrides backend preset when provided, e.g., `41.3111` for `vending-04` ESP32). |
| `lng` | `number` (float) | Optional | `-180.0` – `180.0` | GPS longitude (overrides backend preset when provided, e.g., `69.2797` for `vending-04` ESP32). |

#### Example Payloads

Live telemetry:
```json
{
  "device_id": "vending-01",
  "water_level": 78.4,
  "tds": 42.5,
  "temperature": 13.8,
  "liters_sold": 124.5,
  "locked": false,
  "uptime_sec": 3620,
  "timestamp": "2026-11-28T10:30:00Z",
  "sensor_error": false,
  "buffered": false
}
```

Replayed offline buffered telemetry:
```json
{
  "device_id": "vending-01",
  "water_level": 76.2,
  "tds": 43.1,
  "temperature": 13.9,
  "liters_sold": 135.5,
  "locked": false,
  "uptime_sec": 3630,
  "timestamp": "2026-11-28T10:30:10Z",
  "sensor_error": false,
  "buffered": true
}
```

---

### 3.2 Device Status (LWT + Retained)

- **Topic**: `vending/{device_id}/status`
- **QoS**: `1`
- **Retain**: `true`
- **LWT**: Enabled on client connect

#### Payload Schema (Plain UTF-8 String)

Exact raw UTF-8 string (not wrapped in JSON or extra quotes):

- `ONLINE` — Device is connected and active.
- `OFFLINE` — Device disconnected cleanly or crashed (published automatically by Mosquitto via LWT).

#### Connection Lifecycle

1. **Before `CONNECT`**: Device registers its Last Will and Testament (LWT):
   - Topic: `vending/{device_id}/status`, Payload: `OFFLINE`, QoS: `1`, Retain: `true`.
2. **On `CONNACK` (connected)**: Device subscribes to `vending/{device_id}/command`, publishes `ONLINE` (`QoS = 1`, `retain = true`), and flushes any buffered telemetry in chronological order.
3. **On graceful shutdown (`SIGTERM` / `SIGINT`)**: Device publishes `OFFLINE` (`QoS = 1`, `retain = true`) and disconnects.
4. **On ungraceful failure (`docker kill` / power loss)**: Mosquitto automatically publishes the retained LWT payload `OFFLINE` to all subscribers.

---

### 3.3 Remote Command (Closed-Loop UUID Tracking & Fault Injection)

- **Topic**: `vending/{device_id}/command`
- **QoS**: `1`
- **Retain**: `false` (**MUST NOT be retained**, preventing stale commands from re-executing on reconnect)

#### Payload Schema (JSON)

| Field | Type | Required | Allowed Values | Description |
| :--- | :--- | :---: | :--- | :--- |
| `command_id` | `string` (UUID) | Yes | UUID v4 | Unique correlation ID generated by the backend (`CommandLog`) and echoed back in the device's ACK. |
| `action` | `string` | Yes | See table below | Command action to execute on the target device. |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when the command was dispatched. |

#### Supported Actions

| Action | Category | Device Behavior |
| :--- | :--- | :--- |
| `LOCK` | Control | Sets `locked = true`, halts simulated dispensing, publishes ACK + updated telemetry. |
| `UNLOCK` | Control | Sets `locked = false`, resumes dispensing, publishes ACK + updated telemetry. |
| `REFILL` | Control | Resets `water_level = 100.0`, publishes ACK + updated telemetry. |
| `REBOOT` | Control | Publishes ACK, publishes `OFFLINE`, pauses telemetry for 5 seconds, resets `uptime_sec = 0`, publishes `ONLINE`, and resumes. |
| `SIMULATE_TDS_SPIKE` | Fault Injection | Publishes ACK and forces `tds` to `120–150 ppm` for the next **3** telemetry cycles (triggering `HIGH_TDS`), then returns to normal (`35–55 ppm`). |
| `SIMULATE_SENSOR_FAULT` | Fault Injection | Publishes ACK and emits `sensor_error = true` and `temperature = -99.0` for the next **2** telemetry cycles (triggering `SENSOR_FAULT`), then recovers automatically. |
| `SIMULATE_DROP` | Fault Injection | Publishes ACK, simulates a **20-second** network disconnect while buffering telemetry locally in SQLite, then reconnects and flushes buffered records with `"buffered": true`. |

#### Example Command Payload

```json
{
  "command_id": "550e8400-e29b-41d4-a716-446655440000",
  "action": "LOCK",
  "timestamp": "2026-11-28T10:30:00Z"
}
```

---

### 3.4 Command Acknowledgement (ACK)

- **Topic**: `vending/{device_id}/ack`
- **QoS**: `1`
- **Retain**: `false`
- **Direction**: Simulator -> Backend (which updates `CommandLog` from `PENDING` to `EXECUTED`/`FAILED` and broadcasts to WebSocket `/topic/acks`)

#### Payload Schema (JSON)

| Field | Type | Required | Allowed Values | Description |
| :--- | :--- | :---: | :--- | :--- |
| `command_id` | `string` (UUID) | Yes | Matching UUID | Exact `command_id` received from the command payload. |
| `device_id` | `string` | Yes | `^[a-z0-9-]+$` | Identifier of the acknowledging device. |
| `action` | `string` | Yes | Action name | Echoed action string from the command. |
| `status` | `string` | Yes | `"EXECUTED"` \| `"FAILED"` | Execution outcome on the device. |
| `message` | `string` | Yes | Plain text | Human-readable confirmation or failure reason. |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when execution completed. |

#### Example ACK Payload

```json
{
  "command_id": "550e8400-e29b-41d4-a716-446655440000",
  "device_id": "vending-01",
  "action": "LOCK",
  "status": "EXECUTED",
  "message": "Device locked; water dispensing stopped",
  "timestamp": "2026-11-28T10:30:01Z"
}
```

---

### 3.5 Alert

- **Topic**: `vending/{device_id}/alert`
- **QoS**: `1`
- **Retain**: `false`

#### Payload Schema (JSON)

| Field | Type | Required | Unit / Format | Description |
| :--- | :--- | :---: | :--- | :--- |
| `device_id` | `string` | Yes | `^[a-z0-9-]+$` | Unique kiosk identifier matching `{device_id}` in the topic. |
| `type` | `string` | Yes | Uppercase snake_case | Standardized alert type code (see table below). |
| `message` | `string` | Yes | Plain text | Human-readable alert description for dashboard and Telegram notifications. |
| `value` | `number` (float) | Yes | Metric-specific | Offending metric reading that triggered the alert. |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when the alert was raised. |

#### Backend Alert Rules & Deduplication

| `type` | Trigger Condition | Reset / Deduplication |
| :--- | :--- | :--- |
| `LOW_WATER` | `water_level < 15.0%` | Resets & resolves when `water_level > 20.0%` |
| `DEVICE_OFFLINE` | Status transitions `ONLINE -> OFFLINE` | Resolves when status returns to `ONLINE` |
| `HIGH_TDS` | `tds > 80.0 ppm` | Resets & resolves when `tds <= 75.0 ppm` (60s cooldown) |
| `SENSOR_FAULT` | `sensor_error == true` OR `temperature < -10.0°C` OR `temperature > 60.0°C` | Resets & resolves when `sensor_error == false` and `-10.0 <= temperature <= 60.0` |

#### Example Payload

```json
{
  "device_id": "vending-02",
  "type": "LOW_WATER",
  "message": "Water level dropped to 14.2% (below 15% threshold)",
  "value": 14.2,
  "timestamp": "2026-11-28T10:35:00Z"
}
```

---

## 4. End-to-End Message Flow

```mermaid
flowchart LR
    SIM["Virtual Kiosks (/simulator)\n+ SQLite Store-and-Forward"]
    BROKER["Mosquitto Broker (:1883)"]
    BE["Spring Boot Backend (/backend)\nCommandLog • Alert Engine"]
    DB[("PostgreSQL (:5432)")]
    TG["Telegram Bot (/telegram-bot)"]
    UI["React Dashboard (/dashboard)"]

    SIM -->|"telemetry / status / ack (QoS 1)"| BROKER
    BROKER -->|"command + command_id (QoS 1)"| SIM
    BROKER -->|"vending/+/telemetry, status, ack"| BE
    BE -->|"vending/{id}/command, alert"| BROKER
    BE <--> DB
    BE <-->|"REST + WebSocket/STOMP\n(/topic/telemetry, status, alerts, acks)"| UI
    BROKER -->|"vending/+/alert"| TG
```

---

## 5. Manual Broker Smoke Test

```bash
# Terminal 1 — Subscribe as authenticated backend user
docker compose exec mosquitto mosquitto_sub -h localhost -p 1883 \
  -u backend -P backend_secret -t "vending/#" -v

# Terminal 2 — Dispatch a tracked command as backend user (observe ACK on vending/vending-01/ack)
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -u backend -P backend_secret -t "vending/vending-01/command" -q 1 \
  -m '{"command_id":"11111111-2222-3333-4444-555555555555","action":"SIMULATE_TDS_SPIKE","timestamp":"2026-11-28T10:30:00Z"}'

# Security test — Anonymous publish MUST be rejected (Connection Refused: not authorised)
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/vending-01/command" -m '{"action":"LOCK"}'
```
