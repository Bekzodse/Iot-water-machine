# 3-Minute Live Demo Guide — Smart Water Vending Telemetry System

This guide is a step-by-step live presentation script for demonstrating the complete end-to-end IoT pipeline (Virtual Devices -> MQTT Broker -> Spring Boot Backend -> PostgreSQL -> Live Dashboard & Telegram Bot) in **3 minutes**.

---

## Pre-Demo Checklist (2 Minutes Before Presenting)

1. **Ensure `.env` has your Telegram credentials** (`TELEGRAM_BOT_TOKEN` and `TELEGRAM_ADMIN_CHAT_ID`).
2. **Start from a clean state** so `vending-02` starts fresh at **22% water level** (guaranteeing the automatic low-water alert triggers ~20–30 seconds into the demo):
   ```bash
   docker compose down -v
   docker compose up --build -d
   ```
3. **Confirm every service is healthy:**
   ```bash
   docker compose ps
   ```
   Wait until `water-vending-mosquitto`, `water-vending-postgres`, `water-vending-backend`, and `water-vending-dashboard` all show `(healthy)`.
4. **Arrange 3 visible windows on screen:**
   - **Left (Main):** Browser open to [http://localhost:3000](http://localhost:3000)
   - **Top-Right:** Telegram chat with your bot (or hold phone up / mirror screen)
   - **Bottom-Right:** Terminal streaming simulator logs:
     ```bash
     docker compose logs -f vending-01 vending-02 vending-03
     ```

---

## Live Presentation Script (3 Minutes Total)

### 0:00 – 0:45 | Live Telemetry Streaming & Real-Time Analytics

**What to show:**
1. Point to the **Top KPI Bar** on [http://localhost:3000](http://localhost:3000): **3 Total Machines**, **3 / 3 Online**, rising **Total Liters Sold**, and the green **`Live Stream`** WebSocket indicator in the top-right header.
2. Highlight the **3 Fleet Cards** (`vending-01` at ~85%, `vending-02` at ~22%, `vending-03` at ~60%) — every 5 seconds, water levels drop proportionally to simulated customer purchases while `liters_sold`, `tds`, and `temperature` update smoothly with **no page reloads**.
3. **Click the `vending-01` card** to open its **Live Analytics Panel** below the grid. Point out both live-updating Recharts graphs:
   - **Water Level (%) AreaChart** (with red dashed alert line at `15%`).
   - **TDS (ppm) LineChart** (with amber dashed alert line at `80 ppm`).

**Talking point:**
> *"Each vending machine runs as an independent Docker Digital Twin publishing JSON telemetry over MQTT QoS 1 every 5 seconds. Spring Boot persists each reading in PostgreSQL and immediately fans it out over STOMP WebSockets so both the cards and charts animate live without polling."*

---

### 0:45 – 1:30 | Automatic Low-Water Alert -> Dashboard & Telegram

**What to show:**
1. Focus on **`vending-02`** (started at 22% so it reaches the threshold quickly during the demo):
   - Watch its tank progress bar change from **amber** (`< 35%`) to **red** (`< 15%`).
2. The moment `vending-02` crosses below `15%`:
   - A toast pops up and a **`LOW_WATER`** entry appears in the **Live Alert Feed** sidebar on the right.
   - Simultaneously, **Telegram** chimes with a formatted `💧⚠️ Low Water Level` alert showing `vending-02`, the exact percentage, and UTC timestamp.
3. Point out that the next 5-second telemetry ticks (13%, 11%, etc.) **do not spam duplicate alerts** thanks to backend deduplication/hysteresis.
4. *(Optional 10-second bonus):* In Telegram, send **`/status`** to view the fleet summary, then send **`/refill vending-02`** (or click **Refill** on the dashboard). Watch `vending-02` jump back to **100% (blue bar)** and the `LOW_WATER` alert flip from `Active` to **`Resolved`**.

**Talking point:**
> *"Alert rules live in the backend with hysteresis deduplication: `LOW_WATER` fires once below 15% and only resets once the tank is refilled above 20%. When triggered, the backend saves an `AlertLog` in PostgreSQL, pushes to WebSocket `/topic/alerts`, and publishes to MQTT `vending/vending-02/alert` which our async `aiogram` Telegram bot consumes in real time."*

---

### 1:30 – 2:15 | Bi-Directional Remote Control (`Lock` & `Remote Reboot`)

**What to show:**
Make sure the terminal (`docker compose logs -f vending-01`) is visible next to the browser.

1. Click **`Lock`** on **`vending-01`**:
   - Observe the green confirmation toast (`Command Sent (LOCK)`).
   - Point to the terminal log:
     `Received command on vending/vending-01/command: {"action":"LOCK"}` -> `Device LOCKED — dispensing stopped`.
   - On the dashboard card, **Lock Status** switches to **`Locked`**, the button flips to **`Unlock`**, and `vending-01`'s water level & liters sold stop changing while temperature/TDS keep reporting.
2. Click **`Reboot`** on **`vending-01`**:
   - Terminal logs: `Reboot initiated — publishing OFFLINE and pausing telemetry for 5s`.
   - Dashboard immediately switches `vending-01` to red **`OFFLINE`** and **disables all remote control buttons**.
   - Wait 5 seconds: terminal logs `Reboot complete — uptime_sec reset to 0, publishing ONLINE`, and the dashboard card flips back to green pulsing **`ONLINE`** with controls re-enabled.

**Talking point:**
> *"Commands flow in reverse: Dashboard -> Spring Boot REST API -> MQTT `vending/{id}/command` (QoS 1, non-retained so stale commands never replay) -> target virtual kiosk, which acts on the command immediately."*

---

### 2:15 – 3:00 | Outage Detection & MQTT Last Will and Testament (LWT)

**What to show:**
1. Open a second terminal and stop **`vending-03`**:
   ```bash
   docker stop vending-03
   ```
   *(Tip: To demonstrate an ungraceful power failure where no shutdown handler runs and Mosquitto itself fires the LWT packet, you can alternatively run `docker kill vending-03`!)*
2. Immediately point to three places:
   - **Dashboard (`vending-03` card):** Status badge switches to red **`OFFLINE`**, Online Count drops to `2 / 3`, and `vending-03`'s control buttons become disabled.
   - **Live Alert Feed:** A new **`DEVICE_OFFLINE`** alert appears for `vending-03`.
   - **Telegram:** An immediate **`🔴🔌 Device Offline`** notification arrives for `vending-03`.
3. Bring the kiosk back online to show self-healing recovery:
   ```bash
   docker start vending-03
   ```
   - `vending-03` reconnects, publishes retained `ONLINE`, its card turns green pulsing `ONLINE`, and the `DEVICE_OFFLINE` alert automatically marks itself **`Resolved`**.

**Talking point:**
> *"Every device registers an MQTT Last Will and Testament (`OFFLINE`, retained) before connecting. The moment a machine disconnects or crashes, the broker notifies the backend, which updates the UI and alerts operators on Telegram within seconds — and if we swap these containers for real ESP32 boards speaking the exact same MQTT contract, zero lines of backend or frontend code need to change."*

---

## Quick Q&A Cheat Sheet (For Professor Questions)

- **Q: How would you connect real ESP32 hardware?**
  - *A:* Flash ESP32 with `PubSubClient` pointing at Mosquitto port `1883`, register LWT on `vending/{id}/status`, publish the exact same JSON schema to `vending/{id}/telemetry`, and subscribe to `vending/{id}/command` to toggle a solenoid relay. Zero backend/dashboard/bot changes required.
- **Q: Why use MQTT instead of devices making HTTP POST requests?**
  - *A:* MQTT provides lightweight binary framing, persistent bi-directional TCP connections (so devices behind NAT/firewalls can receive instant `LOCK`/`REBOOT` push commands), QoS 1 delivery guarantees, retained state, and built-in broker-managed LWT crash detection.
- **Q: What happens if a machine stays below 15% water for an hour — does Telegram get spammed every 5 seconds?**
  - *A:* No. `AlertEvaluationService` tracks per-device hysteresis flags (`LOW_WATER` triggers below 15% and resets only above 20%; `HIGH_TDS` triggers above 80 ppm with a 60-second cooldown and resets at `<= 75 ppm`; `DEVICE_OFFLINE` fires strictly on an `ONLINE -> OFFLINE` transition).
