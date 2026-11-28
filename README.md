# Smart Water Vending Telemetry System

A full-stack, hybrid **IoT Digital Twin + Virtual ESP32** monorepo built for a university IoT course. It combines Dockerized virtual smart water vending kiosks (with SQLite Store-and-Forward offline buffering and fault injection) and a **Wokwi ESP32 DevKit v1** firmware node (`vending-04`), communicating over an **authenticated, ACL-hardened Eclipse Mosquitto** MQTT broker with a **Java 21 Spring Boot** backend, **PostgreSQL**, **Swagger/OpenAPI UI**, a **React + Leaflet + Recharts** real-time dashboard, and an async **Telegram Alert & Control Bot** (`aiogram` v3).

---

## 1. Project Overview & Hybrid Digital Twin Architecture

This system pairs **Software-in-the-Loop Digital Twins** (`vending-01`..`03` in Docker) with a **Virtual Hardware ESP32 Node** (`vending-04` in Wokwi) using a single strict MQTT contract ([`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md)):

- **Zero Backend/Frontend Coupling:** The Spring Boot backend, PostgreSQL tables, Telegram bot, and React dashboard cannot tell (and do not care) whether a kiosk is a Python Docker container, a Wokwi virtual ESP32, or a real physical ESP32 deployed in Tashkent.
- **Closed-Loop Command Control (ACK):** Every remote command receives a UUID `command_id`, is tracked in PostgreSQL `command_logs` (`PENDING` -> `EXECUTED` / `FAILED`), acknowledged on `vending/{id}/ack`, and pushed live to the UI via WebSocket `/topic/acks`.
- **Store-and-Forward Offline Buffering:** When a kiosk loses broker connectivity, its local SQLite buffer stores up to 200 telemetry readings and replays them chronologically with `"buffered": true` on reconnect so zero time-series history is lost.
- **Predictive Analytics & Geolocation:** Each kiosk carries Tashkent GPS coordinates (plotted live on an interactive Leaflet/OpenStreetMap view), live depletion forecasting (`estimatedHoursRemaining`, ignoring refill jumps), and real-time UZS revenue tracking.

### Hardware Drop-In Mapping (Implemented in `/firmware-esp32`)

| Telemetry / Control Field | Wokwi & Physical ESP32 Hardware Component |
| :--- | :--- |
| `water_level` (`0–100%`) | `HC-SR04` Ultrasonic sensor (`TRIG=GPIO5`, `ECHO=GPIO18`) |
| `temperature` (`°C`) / `sensor_error` | `DHT22` probe (`SDA=GPIO15`) |
| `tds` (`0–150 ppm`) | Slide potentiometer / Gravity Analog TDS probe (`SIG=GPIO34`, ADC1 Wi-Fi safe) |
| `liters_sold` (`L`) | Flow sensor (`YF-S201`) / Pushbutton (`GPIO27`) |
| `LOCK` / `UNLOCK` / Alert Status | Solenoid relay + Red LED (`GPIO26`) & Green LED (`GPIO25`) |
| `ONLINE` / `OFFLINE` | Native MQTT LWT (`PubSubClient`) + per-device ACL user `vending-04` |

---

## 2. System Architecture

```mermaid
flowchart LR
    subgraph Edge["Hybrid IoT Fleet (Tashkent)"]
        V1["vending-01 • Chilonzor\nDocker Simulator + SQLite Buffer"]
        V2["vending-02 • Yunusobod\nDocker Simulator + SQLite Buffer"]
        V3["vending-03 • Mirzo Ulugbek\nDocker Simulator + SQLite Buffer"]
        V4["vending-04 • Amir Temur Sq\nWokwi ESP32 (HC-SR04, DHT22, TDS, LEDs)"]
    end

    BROKER["Eclipse Mosquitto 2 (:1883)\nAuth (passwd) + Per-Device %u ACL\nQoS 1 • Retained Status • LWT"]

    subgraph Core["Backend, Analytics & Storage"]
        BE["Spring Boot 3 (Java 21 • :8080)\nMQTT Listener • Alert Engine (4 rules)\nCommand ACK Tracker • Forecast & Revenue\nSTOMP/SockJS • Swagger UI (/swagger-ui.html)"]
        DB[("PostgreSQL 16 (:5432)\ndevices • telemetry_records\nalert_logs • command_logs")]
    end

    subgraph Clients["Operator Interfaces"]
        UI["React + Vite + Tailwind (:3000 via Nginx)\nLive Tashkent Leaflet Map • Recharts\nClosed-Loop ACK UI • Fault Injection Drawer"]
        TG["Telegram Alert & Control Bot\n(aiogram v3 + aiomqtt)"]
    end

    V1 & V2 & V3 & V4 -->|"telemetry (live/buffered) • status • ack (QoS 1)"| BROKER
    BROKER -->|"command + command_id (QoS 1)"| V1 & V2 & V3 & V4

    BROKER -->|"vending/+/telemetry, status, ack"| BE
    BE -->|"vending/{id}/command, alert"| BROKER
    BE <--> DB

    BE <-->|"REST /api/* & WebSocket /ws\n(/topic/telemetry, status, alerts, acks)"| UI
    BROKER -->|"vending/+/alert (QoS 1)"| TG
    TG -->|"REST /api/devices & /command"| BE
```

---

## 3. MQTT Contract, Reliability & Security

Full JSON schemas and topic details live in [`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md).

| Topic Pattern | Direction | QoS | Retain | Payload Format |
| :--- | :--- | :---: | :---: | :--- |
| `vending/{device_id}/telemetry` | Device -> Backend | `1` | `false` | JSON: `{device_id, water_level, tds, temperature, liters_sold, locked, uptime_sec, timestamp, sensor_error, buffered, lat, lng}` |
| `vending/{device_id}/status` | Device / Broker -> Backend | `1` | `true` | Plain text: `ONLINE` or `OFFLINE` (LWT) |
| `vending/{device_id}/command` | Backend -> Device | `1` | `false` | JSON: `{command_id, action, timestamp}` |
| `vending/{device_id}/ack` | Device -> Backend | `1` | `false` | JSON: `{command_id, device_id, action, status, message, timestamp}` |
| `vending/{device_id}/alert` | Backend -> Telegram Bot | `1` | `false` | JSON: `{device_id, type, message, value, timestamp}` |

### Alert Engine Rules (Deduplicated with Hysteresis)

- **`LOW_WATER`:** triggers once when `water_level < 15%`, resolves/resets when refilled `> 20%`.
- **`DEVICE_OFFLINE`:** triggers strictly on an `ONLINE -> OFFLINE` transition (including LWT crashes), resolves on `ONLINE`.
- **`HIGH_TDS`:** triggers when `tds > 80 ppm` (60s cooldown), resolves when `<= 75 ppm`.
- **`SENSOR_FAULT`:** triggers when `sensor_error == true` or temperature is outside `[-10°C, 60°C]` (e.g. `-99°C`), resolves upon valid readings.

### MQTT Security (Authentication + Per-Device Topic ACLs)

Mosquitto enforces `allow_anonymous false` with hashed credentials generated automatically at startup by [`mosquitto/docker-entrypoint.sh`](./mosquitto/docker-entrypoint.sh) and least-privilege rules in [`mosquitto/config/acl`](./mosquitto/config/acl):

| Principal | Default Dev Credentials (`.env.example`) | Permitted Topics |
| :--- | :--- | :--- |
| `backend` | `backend` / `backend_secret` | `readwrite vending/#`, `read $SYS/broker/version` |
| `telegram_bot` | `telegram_bot` / `bot_secret` | `read vending/+/alert`, `read vending/+/status` |
| `vending-01`..`04` | `vending-XX` / `device_secret` | `write vending/%u/{telemetry,status,ack}`, `read vending/%u/command` |

Verify that unauthenticated clients are immediately rejected (`Connection Refused: not authorised`):

```bash
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/vending-01/command" -m '{"action":"LOCK"}'
```

---

## 4. Monorepo Structure

```text
.
├── mosquitto/               # Mosquitto 2 config, ACLs, and dynamic mosquitto_passwd entrypoint
├── simulator/               # Python (paho-mqtt v2) Digital Twins + SQLite Store-and-Forward + Fault Injection
├── firmware-esp32/          # Hybrid Wokwi ESP32 node (vending-04): diagram.json, sketch.ino, libraries.txt, wokwi.toml
├── backend/                 # Java 21 + Spring Boot 3.3 + JPA + PostgreSQL + STOMP + Paho + Swagger/OpenAPI
├── telegram-bot/            # Python async alert & control bot (aiogram v3 + aiomqtt)
├── dashboard/               # React 18 + Vite + Tailwind + Leaflet Map + Recharts + ACK UI + Nginx
├── docker-compose.yml       # Full 8-container orchestration with staged healthchecks
├── .env.example             # Environment variables template (MQTT auth, pricing, Telegram)
├── MQTT_CONTRACT.md         # Canonical MQTT contract specification
└── DEMO_GUIDE.md            # Step-by-step live university presentation script
```

---

## 5. Setup & Running Locally

### Prerequisites

- **Docker Desktop** (or Docker Engine + Docker Compose v2)
- *(Optional for Hybrid ESP32)* VS Code with **Wokwi extension** or a browser on [wokwi.com](https://wokwi.com)

### Step 1: Clone & Configure Environment

```bash
git clone https://github.com/Bekzodse/Iot-water-machine.git
cd Iot-water-machine
cp .env.example .env
```

### Step 2: Configure Telegram Bot (Optional, Recommended for Live Alerts)

> If `TELEGRAM_BOT_TOKEN` is left unset, the bot logs a warning and exits cleanly while all other services run normally.

1. Message **`@BotFather`** on Telegram -> `/newbot` -> paste the token into `TELEGRAM_BOT_TOKEN=` in `.env`.
2. Start the stack (`docker compose up --build -d`), open your bot in Telegram, and send **`/start`** — it replies with your numeric Chat ID.
3. Paste that ID into `TELEGRAM_ADMIN_CHAT_ID=` in `.env` and run `docker compose up -d telegram-bot`.

### Step 3: Launch the Full Stack

```bash
docker compose up --build -d
docker compose ps
```

### Step 4: Connect Hybrid Wokwi ESP32 (`vending-04`)

Follow [`firmware-esp32/README.md`](./firmware-esp32/README.md) to launch `vending-04` either locally via **VS Code Wokwi IoT Gateway** (`host.wokwi.internal:1883`) or in the browser via **wokwi.com** (ngrok TCP tunnel or EMQX Cloud).

### Service URLs

| Service | URL |
| :--- | :--- |
| **Live React Dashboard & Tashkent Map** | [http://localhost:3000](http://localhost:3000) |
| **Swagger / OpenAPI Interactive Docs** | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) |
| **Spring Boot Healthcheck** | [http://localhost:8080/actuator/health](http://localhost:8080/actuator/health) |
| **Authenticated MQTT Broker** | `localhost:1883` |
| **PostgreSQL Database** | `localhost:5432` (`water_vending`) |

---

## 6. REST API & Telegram Commands

### Backend REST API (Explore Live at `/swagger-ui.html`)

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/devices` | All machines with current state, Tashkent `lat`/`lng`, depletion forecast, revenue (`UZS`), and buffered count |
| `GET` | `/api/devices/{deviceId}/telemetry?limit=30` | Chronological telemetry history for charts (includes `buffered` & `sensorError` flags) |
| `GET` | `/api/devices/{deviceId}/analytics` | Depletion rate (`L/h`, `%/h`), `estimatedHoursRemaining`, `dailyRevenueUzs`, `bufferedRecordsCount` |
| `GET` | `/api/devices/{deviceId}/commands?limit=10` | Closed-loop command ACK history (`PENDING`, `EXECUTED`, `FAILED`) |
| `POST` | `/api/devices/{deviceId}/command` | Dispatch `LOCK`, `UNLOCK`, `REBOOT`, `REFILL`, `SIMULATE_TDS_SPIKE`, `SIMULATE_SENSOR_FAULT`, `SIMULATE_DROP` |
| `GET` | `/api/alerts?limit=20` | Recent alert logs (`LOW_WATER`, `DEVICE_OFFLINE`, `HIGH_TDS`, `SENSOR_FAULT`) |

### Telegram Bot Commands

| Command | Action |
| :--- | :--- |
| `/start` or `/help` | Show command menu & your Telegram Chat ID |
| `/status` | Live summary of water level, TDS, online/offline & lock status across all kiosks |
| `/lock <device_id>` / `/unlock <device_id>` | Lock or unlock a machine via Backend REST -> MQTT |
| `/refill <device_id>` | Reset tank level to `100%` |
| `/reboot <device_id>` | Trigger a simulated 5-second remote reboot |

---

## 7. Live University Demo Walkthrough

See **[`DEMO_GUIDE.md`](./DEMO_GUIDE.md)** for the full rehearsal-ready presentation script covering Live Map, Command ACK, Fault Injection, Offline Buffering, MQTT Security Rejection, Wokwi ESP32 slider interaction, and Swagger UI.
