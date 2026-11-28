# Smart Water Vending Telemetry System — MQTT Contract

This document defines the canonical MQTT messaging contract shared by all services in the **Smart Water Vending Telemetry System** monorepo:

- **Virtual Devices (`/simulator`)**: Python (`paho-mqtt`) containers simulating smart water vending kiosks.
- **Backend (`/backend`)**: Java 21 / Spring Boot service persisting telemetry/alerts in PostgreSQL, dispatching commands, and streaming updates to the dashboard via WebSocket/STOMP.
- **Telegram Alert Bot (`/telegram-bot`)**: Python (`aiogram` v3) service sending real-time alerts and handling operator interactions.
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
| **Authentication (local dev)** | Anonymous (`allow_anonymous true`) |
| **Encoding** | UTF-8 |
| **Timestamp Format** | ISO-8601 UTC (`YYYY-MM-DDTHH:MM:SSZ`, e.g. `2026-11-28T10:30:00Z`) |

### Naming Conventions

- **`device_id`**: Lowercase alphanumeric slug with hyphens (regex: `^[a-z0-9-]+$`), e.g. `kiosk-001`, `kiosk-002`, `kiosk-003`. Must not contain `/`, `+`, `#`, or whitespace.
- **MQTT Client IDs**:
  - Simulators: `sim-{device_id}` (e.g., `sim-kiosk-001`)
  - Backend: `water-vending-backend`
  - Telegram Bot: `water-vending-telegram-bot`
- **Recommended Keepalive**: `15`–`30` seconds for virtual devices so Last Will and Testament (LWT) triggers promptly after an unexpected disconnect or container crash.

---

## 2. Topic Overview

| Purpose | Topic Pattern | Publisher(s) | Subscriber(s) | QoS | Retain | LWT | Payload Type |
| :--- | :--- | :--- | :--- | :---: | :---: | :---: | :--- |
| **Telemetry** | `vending/{device_id}/telemetry` | Simulator | Backend | `1` | `false` | No | JSON object |
| **Status** | `vending/{device_id}/status` | Simulator (and Broker on LWT) | Backend, Telegram Bot | `1` | `true` | Yes (`OFFLINE`) | Plain text (`ONLINE` / `OFFLINE`) |
| **Command** | `vending/{device_id}/command` | Backend | Simulator | `1` | `false` | No | JSON object |
| **Alert** | `vending/{device_id}/alert` | Simulator (and/or Backend) | Backend, Telegram Bot | `1` | `false` | No | JSON object |

### Wildcard Subscriptions for Consumers

- Backend subscribes to:
  - `vending/+/telemetry` (QoS 1)
  - `vending/+/status` (QoS 1)
  - `vending/+/alert` (QoS 1)
- Telegram Bot subscribes to:
  - `vending/+/alert` (QoS 1)
  - `vending/+/status` (QoS 1)
- Each Simulator subscribes to its own command topic only:
  - `vending/{device_id}/command` (QoS 1)

---

## 3. Topic Specifications

### 3.1 Telemetry

- **Topic**: `vending/{device_id}/telemetry`
- **QoS**: `1` (At least once)
- **Retain**: `false`
- **Publish Cadence**: Periodic (default every `5` seconds, configurable via environment variable) and immediately after executing a state-changing command (`LOCK`, `UNLOCK`, `REFILL`).

#### Payload Schema (JSON)

| Field | Type | Required | Unit / Range | Description |
| :--- | :--- | :---: | :--- | :--- |
| `device_id` | `string` | Yes | `^[a-z0-9-]+$` | Unique kiosk identifier; must match `{device_id}` in the topic. |
| `water_level` | `number` (float) | Yes | `0.0` – `100.0` (`%`) | Remaining water tank level percentage. |
| `tds` | `number` (float) | Yes | `>= 0.0` (`ppm`) | Total Dissolved Solids water quality measurement. |
| `temperature` | `number` (float) | Yes | `-10.0` – `60.0` (`°C`) | Internal tank/chiller water temperature. |
| `liters_sold` | `number` (float) | Yes | `>= 0.0` (`L`) | Cumulative total liters dispensed by the kiosk. |
| `locked` | `boolean` | Yes | `true` / `false` | Whether the kiosk dispenser is locked (`true`) or operational (`false`). |
| `uptime_sec` | `integer` | Yes | `>= 0` (`seconds`) | Elapsed seconds since the device booted or last rebooted. |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when the reading was recorded. |

#### Example Payload

```json
{
  "device_id": "kiosk-001",
  "water_level": 78.4,
  "tds": 42.5,
  "temperature": 11.8,
  "liters_sold": 1245.5,
  "locked": false,
  "uptime_sec": 3620,
  "timestamp": "2026-11-28T10:30:00Z"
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

1. **Before `CONNECT`**: Simulator registers its Last Will and Testament (LWT):
   - Topic: `vending/{device_id}/status`
   - Payload: `OFFLINE`
   - QoS: `1`
   - Retain: `true`
2. **On `CONNACK` (connected)**: Simulator publishes `ONLINE` to `vending/{device_id}/status` with `QoS = 1`, `retain = true`.
3. **On graceful shutdown (`SIGTERM` / `SIGINT`)**: Simulator publishes `OFFLINE` (`QoS = 1`, `retain = true`) and then sends `DISCONNECT`.
4. **On ungraceful failure (e.g., `docker kill` or network loss)**: After the keepalive window expires, Mosquitto automatically publishes the retained LWT payload `OFFLINE` to all subscribers.
5. **Late subscribers**: Because `retain = true`, any newly started backend or Telegram bot immediately receives the last known status for every device.

---

### 3.3 Remote Command

- **Topic**: `vending/{device_id}/command`
- **QoS**: `1`
- **Retain**: `false` (**MUST NOT be retained**, to prevent stale commands from re-executing when a device reconnects)

#### Payload Schema (JSON)

| Field | Type | Required | Allowed Values | Description |
| :--- | :--- | :---: | :--- | :--- |
| `action` | `string` | Yes | `"LOCK"`, `"UNLOCK"`, `"REBOOT"`, `"REFILL"` | Command action to execute on the target device. |

#### Supported Actions

| Action | Device Behavior |
| :--- | :--- |
| `LOCK` | Sets `locked = true`, halts simulated dispensing/sales, and immediately publishes updated telemetry. |
| `UNLOCK` | Sets `locked = false`, resumes normal dispensing/sales, and immediately publishes updated telemetry. |
| `REBOOT` | Simulates a kiosk restart: publishes `OFFLINE`, pauses briefly, resets `uptime_sec = 0`, reconnects/publishes `ONLINE`, and resumes telemetry. |
| `REFILL` | Simulates a tank refill: resets `water_level = 100.0`, clears active low-water alert cooldowns, and immediately publishes updated telemetry. |

> Unknown actions or invalid JSON payloads must be logged as warnings by the simulator and safely ignored without crashing the device process.

#### Example Payloads

```json
{
  "action": "LOCK"
}
```

```json
{
  "action": "REFILL"
}
```

---

### 3.4 Alert

- **Topic**: `vending/{device_id}/alert`
- **QoS**: `1`
- **Retain**: `false`

#### Payload Schema (JSON)

| Field | Type | Required | Unit / Format | Description |
| :--- | :--- | :---: | :--- | :--- |
| `device_id` | `string` | Yes | `^[a-z0-9-]+$` | Unique kiosk identifier matching `{device_id}` in the topic. |
| `type` | `string` | Yes | Uppercase snake_case | Machine-readable alert type code (see standard types below). |
| `message` | `string` | Yes | Plain text | Human-readable alert description for dashboard and Telegram notifications. |
| `value` | `number` (float) | Yes | Metric-specific | Metric value that triggered the alert (e.g., `12.4` for `%` water level, `365.0` for `ppm` TDS). |
| `timestamp` | `string` | Yes | ISO-8601 UTC | UTC timestamp when the alert was generated. |

#### Standard Alert Types & Default Thresholds

| `type` | Default Trigger Condition | Unit of `value` |
| :--- | :--- | :--- |
| `LOW_WATER` | `water_level <= 20.0` (and `> 5.0`) | `%` |
| `CRITICAL_WATER` | `water_level <= 5.0` | `%` |
| `HIGH_TDS` | `tds >= 300.0` | `ppm` |
| `HIGH_TEMPERATURE` | `temperature >= 25.0` | `°C` |
| `LOW_TEMPERATURE` | `temperature <= 2.0` | `°C` |
| `SYSTEM_FAULT` | Simulated hardware/sensor fault | fault code (`number`) |

> **Alert Throttling / Cooldown**: Publishers should apply a cooldown window (e.g., `60` seconds per `(device_id, type)`) or state-transition gating so persistent anomalies do not flood the broker, database, or Telegram chat.

#### Example Payload

```json
{
  "device_id": "kiosk-001",
  "type": "LOW_WATER",
  "message": "Water tank level dropped below 20% threshold",
  "value": 14.2,
  "timestamp": "2026-11-28T10:35:00Z"
}
```

---

## 4. End-to-End Message Flow

```mermaid
flowchart LR
    SIM["Virtual Kiosks (/simulator)"]
    BROKER["Mosquitto Broker (:1883)"]
    BE["Spring Boot Backend (/backend)"]
    DB[("PostgreSQL (:5432)")]
    TG["Telegram Bot (/telegram-bot)"]
    UI["React Dashboard (/dashboard)"]

    SIM -->|"telemetry / status / alert (QoS 1)"| BROKER
    BROKER -->|"command (QoS 1)"| SIM
    BROKER -->|"vending/+/telemetry, status, alert"| BE
    BE -->|"vending/{device_id}/command"| BROKER
    BE <--> DB
    BE <-->|"REST + WebSocket/STOMP"| UI
    BROKER -->|"vending/+/alert, status"| TG
```

---

## 5. Manual Broker Smoke Test (Step 1)

After starting the infrastructure (`docker compose up -d`), you can verify the MQTT contract directly inside the `mosquitto` container:

```bash
# Terminal 1 — Subscribe to all vending topics
docker compose exec mosquitto mosquitto_sub -h localhost -p 1883 -t "vending/#" -v

# Terminal 2 — Publish a test status (retained)
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/kiosk-001/status" -q 1 -r -m "ONLINE"

# Terminal 2 — Publish a test telemetry message
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/kiosk-001/telemetry" -q 1 \
  -m '{"device_id":"kiosk-001","water_level":85.0,"tds":38.2,"temperature":12.1,"liters_sold":410.0,"locked":false,"uptime_sec":120,"timestamp":"2026-11-28T10:30:00Z"}'

# Terminal 2 — Publish a test command
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/kiosk-001/command" -q 1 \
  -m '{"action":"LOCK"}'

# Terminal 2 — Publish a test alert
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/kiosk-001/alert" -q 1 \
  -m '{"device_id":"kiosk-001","type":"LOW_WATER","message":"Water tank level below 20%","value":15.5,"timestamp":"2026-11-28T10:35:00Z"}'
```
