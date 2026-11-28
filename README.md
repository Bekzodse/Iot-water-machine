# Smart Water Vending Telemetry System

A complete, hardware-less **IoT Digital Twin** monorepo built for a university IoT course. It simulates a fleet of connected smart water vending kiosks streaming real-time telemetry over **MQTT**, processed by a **Java 21 Spring Boot** backend with **PostgreSQL** persistence, live **WebSocket/STOMP** updates on a **React + Tailwind + Recharts** dashboard, and instant operator alerts & remote control via a **Telegram Bot** (`aiogram` v3).

---

## 1. Project Overview & Digital Twin Approach

Instead of blocking development on physical sensors and wiring, this system applies a **Digital Twin (Software-in-the-Loop)** architecture:

- Each virtual kiosk (`vending-01`, `vending-02`, `vending-03`) runs inside its own isolated Docker container (`simulator/simulator.py`), modeling a 500L water tank, simulated customer purchases, TDS water-quality fluctuations (with rare filter spikes), internal chiller temperature, uptime, and remote actuator commands (`LOCK`, `UNLOCK`, `REFILL`, `REBOOT`).
- All communication flows strictly through an **Eclipse Mosquitto** MQTT broker following [`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md).

### Hardware Drop-In Compatibility (ESP32 Migration)

Because the backend, database, Telegram bot, and web dashboard have **zero coupling** to the Python simulator—they only know the MQTT topics and JSON payloads—you can replace any virtual container with physical **ESP32** hardware with **zero backend or frontend code changes**:

| Simulated Metric / Actuator | Equivalent Physical ESP32 Hardware |
| :--- | :--- |
| `water_level` (`%`) | Ultrasonic sensor (`HC-SR04` / `JSN-SR04T`) mounted at top of tank |
| `tds` (`ppm`) | Analog TDS water quality probe (`Gravity Analog TDS Sensor`) |
| `temperature` (`°C`) | Waterproof digital probe (`DS18B20`) |
| `liters_sold` (`L`) | Hall-effect water flow sensor (`YF-S201`) |
| `LOCK` / `UNLOCK` command | Relay module controlling the solenoid dispensing valve |
| `REBOOT` command | `ESP.restart()` |
| `ONLINE` / `OFFLINE` status | Native MQTT LWT configured via `PubSubClient` / `ESP-IDF mqtt_client` |

Simply flash an ESP32 to connect to the same Mosquitto broker (`port 1883`) using the topics in [`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md), stop the corresponding Docker simulator container, and the physical kiosk seamlessly appears on the dashboard and Telegram bot.

---

## 2. System Architecture

```mermaid
flowchart LR
    subgraph Edge["Virtual IoT Fleet (Digital Twins — Docker)"]
        V1["vending-01\n(Main Building • 85%)"]
        V2["vending-02\n(Engineering • 22%)"]
        V3["vending-03\n(Dormitory A • 60%)"]
    end

    BROKER["Eclipse Mosquitto\nMQTT Broker (:1883)"]

    subgraph Core["Backend & Storage"]
        BE["Spring Boot 3 (Java 21)\nMQTT Listener • Alert Engine\nREST API • STOMP/SockJS (:8080)"]
        DB[("PostgreSQL 16\ndevices • telemetry_records\nalert_logs (:5432)")]
    end

    subgraph Clients["Operator Interfaces"]
        UI["React + Vite + Tailwind\nRecharts Dashboard\nvia Nginx (:3000)"]
        TG["Telegram Bot\n(aiogram v3 + aiomqtt)"]
    end

    V1 & V2 & V3 -->|"telemetry & status (QoS 1)"| BROKER
    BROKER -->|"command (QoS 1)"| V1 & V2 & V3

    BROKER -->|"vending/+/telemetry\nvending/+/status"| BE
    BE -->|"vending/{id}/command\nvending/{id}/alert"| BROKER
    BE <--> DB

    BE <-->|"REST /api/* & WebSocket /ws\n(/topic/telemetry, status, alerts)"| UI
    BROKER -->|"vending/+/alert (QoS 1)"| TG
    TG -->|"REST /api/devices & /command"| BE
```

---

## 3. MQTT Topics, QoS, Retain & LWT

Full payload schemas and examples are documented in [`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md).

| Topic Pattern | Direction | QoS | Retain | Payload Format |
| :--- | :--- | :---: | :---: | :--- |
| `vending/{device_id}/telemetry` | Device -> Backend | `1` | `false` | JSON: `{device_id, water_level, tds, temperature, liters_sold, locked, uptime_sec, timestamp}` |
| `vending/{device_id}/status` | Device / Broker -> Backend | `1` | `true` | Plain text: `ONLINE` or `OFFLINE` |
| `vending/{device_id}/command` | Backend -> Device | `1` | `false` | JSON: `{action: "LOCK" \| "UNLOCK" \| "REBOOT" \| "REFILL"}` |
| `vending/{device_id}/alert` | Backend -> Telegram Bot | `1` | `false` | JSON: `{device_id, type, message, value, timestamp}` |

### Key MQTT Reliability Patterns Used

- **QoS 1 (At-Least-Once Delivery):** Telemetry, commands, status transitions, and alerts use `QoS 1` so messages are acknowledged (`PUBACK`) and survive brief network hiccups without silent packet loss.
- **Retained Status (`retain=true`):** Mosquitto stores the latest `ONLINE`/`OFFLINE` status per kiosk so newly restarted backend or monitoring services immediately learn the fleet's current connectivity state.
- **Non-Retained Commands (`retain=false`):** Commands are intentionally never retained so a kiosk does not re-execute stale `REBOOT` or `LOCK` commands upon reconnecting.
- **Last Will and Testament (LWT):** Before connecting, each device registers an LWT on `vending/{device_id}/status` with payload `OFFLINE` (`QoS 1`, `retain=true`). If a kiosk crashes, loses power, or is stopped abruptly (`docker kill` / `docker stop`), Mosquitto notifies the backend, which immediately updates the dashboard badge to red `OFFLINE` and triggers a `DEVICE_OFFLINE` alert on Telegram.
- **Alert Deduplication & Hysteresis:**
  - `LOW_WATER`: triggers once when `water_level < 15%`, resets only when refilled above `20%`.
  - `DEVICE_OFFLINE`: triggers strictly on an `ONLINE -> OFFLINE` state transition.
  - `HIGH_TDS`: triggers when `tds > 80 ppm` with hysteresis reset (`<= 75 ppm`) and a 60-second cooldown.
  - `SENSOR_FAULT`: triggers when `sensor_error == true` or temperature is outside `[-10°C, 60°C]`.

### MQTT Security (Authentication + Per-Device Topic ACLs)

Mosquitto enforces `allow_anonymous false` with hashed credentials generated automatically at container startup by [`mosquitto/docker-entrypoint.sh`](./mosquitto/docker-entrypoint.sh) from `.env` variables and topic-level rules in [`mosquitto/config/acl`](./mosquitto/config/acl):

| Principal | Default Dev Credentials (`.env.example`) | Permitted Topics |
| :--- | :--- | :--- |
| `backend` | `backend` / `backend_secret` | `readwrite vending/#`, `read $SYS/broker/version` |
| `telegram_bot` | `telegram_bot` / `bot_secret` | `read vending/+/alert`, `read vending/+/status` |
| `vending-01`..`04` | `vending-XX` / `device_secret` | `write vending/%u/{telemetry,status,ack}`, `read vending/%u/command` |

Verify that unauthenticated clients are rejected (`Connection Refused: not authorised`):

```bash
docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
  -t "vending/vending-01/command" -m '{"action":"LOCK"}'
```

---

## 4. Tech Stack & Monorepo Layout

```text
.
├── mosquitto/               # Eclipse Mosquitto 2 broker config (port 1883, persistence)
│   └── config/mosquitto.conf
├── simulator/               # Python (paho-mqtt v2) virtual water vending devices
├── backend/                 # Java 21 + Spring Boot 3.3 + JPA + PostgreSQL + STOMP/SockJS + Paho
├── telegram-bot/            # Python async alert & control bot (aiogram v3 + aiomqtt)
├── dashboard/               # React 18 + Vite + Tailwind CSS + Recharts + Nginx reverse proxy
├── docker-compose.yml       # Full 8-container orchestration with healthchecks
├── .env.example             # Environment configuration template
├── MQTT_CONTRACT.md         # Canonical MQTT topics and JSON payload specification
└── DEMO_GUIDE.md            # 3-minute live university presentation script
```

---

## 5. Setup & Running Locally

### Prerequisites

- **Docker Desktop** (or Docker Engine + Docker Compose v2)

### Step 1: Clone & Configure Environment

```bash
git clone https://github.com/Bekzodse/Iot-water-machine.git
cd Iot-water-machine
cp .env.example .env
```

### Step 2: Configure Telegram Bot (Optional, Recommended for Live Alerts)

> If you skip this step, the rest of the stack starts normally and `telegram-bot` logs a warning and exits cleanly without crashing.

1. **Create a Bot & Get Your Token (`TELEGRAM_BOT_TOKEN`):**
   - Open Telegram and search for **`@BotFather`**.
   - Send `/newbot`, follow the prompts to pick a name and username (ending in `bot`).
   - Copy the HTTP API token BotFather gives you and paste it into `.env`:
     ```env
     TELEGRAM_BOT_TOKEN=123456789:ABCdefGHIjklMNOpqrsTUVwxyz
     ```

2. **Find Your Admin Chat ID (`TELEGRAM_ADMIN_CHAT_ID`):**
   - Start the stack once (`docker compose up --build -d`) with `TELEGRAM_BOT_TOKEN` set.
   - Open your new bot in Telegram and send **`/start`** — the bot automatically replies with your numeric Chat ID (`TELEGRAM_ADMIN_CHAT_ID=...`).
   - *(Alternative: send `/start` to `@userinfobot` in Telegram to see your numeric ID.)*
   - Paste your Chat ID into `.env`:
     ```env
     TELEGRAM_ADMIN_CHAT_ID=123456789
     ```
   - Recreate the bot container to apply it:
     ```bash
     docker compose up -d telegram-bot
     ```

### Step 3: Build & Launch the Full Stack

```bash
docker compose up --build -d
```

Check that all containers start cleanly in order (`mosquitto` & `postgres` -> `backend` -> `vending-01/02/03`, `telegram-bot`, `dashboard`):

```bash
docker compose ps
```

### Step 4: Access the Services

| Service | URL / Endpoint |
| :--- | :--- |
| **Live React Dashboard** | [http://localhost:3000](http://localhost:3000) |
| **Spring Boot REST API** | [http://localhost:8080/api/devices](http://localhost:8080/api/devices) |
| **Backend Healthcheck** | [http://localhost:8080/actuator/health](http://localhost:8080/actuator/health) |
| **MQTT Broker** | `localhost:1883` |
| **PostgreSQL** | `localhost:5432` (`water_vending`) |

---

## 6. REST API & Telegram Command Reference

### Backend REST Endpoints

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/devices` | Current state of all vending machines |
| `GET` | `/api/devices/{deviceId}/telemetry?limit=30` | Recent telemetry readings (chronological for charts) |
| `GET` | `/api/alerts?limit=20` | Recent alert logs (newest first) |
| `POST` | `/api/devices/{deviceId}/command` | Dispatch `{"action": "LOCK" \| "UNLOCK" \| "REBOOT" \| "REFILL"}` via MQTT |

### Telegram Bot Commands

| Command | Action |
| :--- | :--- |
| `/start` or `/help` | Display command menu and your Telegram Chat ID |
| `/status` | Live summary of water level, TDS, status, and lock state across all kiosks |
| `/lock <device_id>` | Remotely lock a vending machine (e.g. `/lock vending-01`) |
| `/unlock <device_id>` | Unlock a vending machine |
| `/refill <device_id>` | Simulate refilling the tank to 100% (e.g. `/refill vending-02`) |
| `/reboot <device_id>` | Trigger a simulated 5-second remote reboot |

---

## 7. Live University Demo

Follow the timed 3-minute presentation walkthrough in **[`DEMO_GUIDE.md`](./DEMO_GUIDE.md)**.
