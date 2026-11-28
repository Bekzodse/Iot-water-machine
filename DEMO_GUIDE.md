# Live University Demo Guide — Smart Water Vending Telemetry System

A complete, timed presentation script showcasing every engineering layer of the system:
**Live Tashkent Map -> Closed-Loop Command ACK -> Fault Injection & Offline Buffer Recovery -> MQTT Security Rejection & LWT -> Hybrid Wokwi ESP32 Hardware -> Swagger/OpenAPI UI**.

---

## Pre-Demo Preparation (2 Minutes Before Presenting)

1. **Verify `.env`** contains `TELEGRAM_BOT_TOKEN`, `TELEGRAM_ADMIN_CHAT_ID`, and the MQTT credentials (`backend_secret`, `bot_secret`, `device_secret`).
2. **Start clean** so `vending-02` begins at **22% water** and triggers an automatic `LOW_WATER` alert shortly into the demo:
   ```bash
   docker compose down -v
   docker compose up --build -d
   docker compose ps
   ```
   Confirm `water-vending-mosquitto`, `water-vending-postgres`, `water-vending-backend`, and `water-vending-dashboard` are all **`(healthy)`**.
3. **Prepare 4 windows/tabs:**
   - **Tab 1:** Dashboard — [http://localhost:3000](http://localhost:3000)
   - **Tab 2:** Swagger UI — [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)
   - **Side Window 1:** Telegram chat with your bot (`@watermachinevending_bot`)
   - **Side Window 2:** Terminal streaming simulator logs:
     ```bash
     docker compose logs -f vending-01 vending-02 vending-03
     ```
   - *(Optional Window 3 for Act 5):* VS Code Wokwi (`firmware-esp32`) or `wokwi.com` running `vending-04`.

---

## Step-by-Step Live Walkthrough

### Scene 1 — Live Tashkent Map, Predictive Analytics & Revenue

1. Open [http://localhost:3000](http://localhost:3000):
   - Point out the **5 KPI cards**: Total Machines, Online Count, Total Liters Sold, **Total Fleet Revenue (`UZS`)**, and Active Alerts, plus the green **`Live Stream`** STOMP WebSocket badge.
   - Show the **Live Tashkent Fleet Map** (OpenStreetMap/Leaflet) with color-coded pins:
     - **Green** (`vending-01` Chilonzor ~85%, `vending-03` Mirzo Ulug'bek ~60%)
     - **Amber** (`vending-02` Yunusobod ~22% — dropping toward red `< 15%`!)
2. **Click the `vending-01` marker on the map**:
   - Popup displays live status, water level, TDS, and UZS revenue, and automatically selects `vending-01` in the **Live Analytics Panel** below.
   - Show the Recharts **Water Level AreaChart** and **TDS LineChart** updating live every 5 seconds, plus **`Est. Time Left`** and **`Revenue: X,XXX UZS`** on every card.
3. As **`vending-02`** naturally drops below `15%`:
   - Its map marker & progress bar turn **red**, a **`LOW_WATER`** alert enters the **Live Alert Feed**, and **Telegram** immediately chimes with `💧⚠️ Low Water Level`.
   - *(Bonus)* Send `/status` and `/refill vending-02` in Telegram -> watch `vending-02` jump to `100%` (green marker, blue bar, alert marked `Resolved`)!

---

### Scene 2 — Closed-Loop Control & Command ACK

1. Keep the terminal tailing `vending-01` visible alongside the dashboard.
2. Click **`Lock`** on **`vending-01`**:
   - Observe the button briefly showing **`Pending ACK...`** (backed by UUID `command_id` saved as `PENDING` in PostgreSQL `command_logs`).
   - Within milliseconds, the simulator logs `Device LOCKED` + `Published ACK -> vending/vending-01/ack (status=EXECUTED)`.
   - The backend broadcasts `/topic/acks` -> the card shows an **`Executed`** badge, a confirmation toast appears, **Est. Time Left** changes to **`Paused / Locked`**, and the **Recent Command ACK History** table below the charts shows `LOCK -> EXECUTED`.
3. Click **`Reboot`** on **`vending-01`**:
   - Simulator logs `Reboot initiated — publishing OFFLINE and pausing telemetry for 5s`.
   - Dashboard badge flips to red **`OFFLINE`** (disabling controls), then automatically recovers to green pulsing **`ONLINE`** 5 seconds later with `uptime_sec: 0`.

---

### Scene 3 — Fault Injection (TDS Spike, Sensor Fault & 20s Offline Buffer Recovery)

1. Expand the collapsible **`Demo / Fault Injection`** panel for **`vending-01`**.
2. Click **`Simulate TDS Spike`**:
   - `Pending ACK...` -> `Executed`.
   - Over the next 3 telemetry ticks, TDS spikes to `120–150 ppm` on the live Recharts **TDS LineChart** (crossing the `80 ppm` dashed line) -> triggers **`HIGH_TDS`** alert in the Alert Feed & **Telegram**!
3. Click **`Simulate Sensor Fault`**:
   - Simulator sends `temperature: -99.0` and `sensor_error: true` for 2 cycles -> triggers **`SENSOR_FAULT`** alert + red `Sensor Fault` badge on the card & red marker on the map -> recovers cleanly on tick 3.
4. Click **`Simulate 20s Network Drop (Test Offline Buffer)`**:
   - Watch simulator logs: `Broker disconnected — buffered telemetry locally (1/200 stored ... 4/200 stored)`.
   - After 20 seconds, `vending-01` reconnects and logs: `Flushing 4 buffered telemetry record(s) in chronological order...`.
   - On the dashboard, a **`Recovered from Offline Buffer`** toast pops up, buffered recovery badges appear on the card & analytics header, and zero time-series points were lost!

---

### Scene 4 — MQTT Security Rejection Proof & LWT Outage Detection

1. **Prove anonymous connections are blocked** (`allow_anonymous false`):
   ```bash
   docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
     -t "vending/vending-01/command" -m '{"action":"LOCK"}'
   ```
   Expected output: **`Connection error: Connection Refused: not authorised.`**

2. **Prove per-device ACL isolation** (`vending-01` cannot publish commands to `vending-02`):
   ```bash
   docker compose exec mosquitto mosquitto_pub -h localhost -p 1883 \
     -u vending-01 -P device_secret \
     -t "vending/vending-02/command" -m '{"action":"LOCK"}'
   docker compose logs --tail=5 mosquitto
   ```
   Mosquitto logs `Denied PUBLISH from ... (vending/vending-02/command)` — `vending-02` remains completely unaffected!

3. **Prove LWT Outage Detection on `vending-03`**:
   ```bash
   docker stop vending-03
   # (Or use `docker kill vending-03` for an instant hard power-cut LWT demo!)
   ```
   - **`vending-03`** turns red **`OFFLINE`** on the Tashkent map & fleet card, its controls disable, and **`DEVICE_OFFLINE`** fires on the Dashboard & **Telegram**.
   - Restore it with `docker start vending-03` -> automatically returns `ONLINE` and resolves the alert.

---

### Scene 5 — Hybrid Wokwi ESP32 (`vending-04`) Live Sensor Interaction

1. Start **`vending-04`** in VS Code Wokwi (`Wokwi: Start Simulator`) or `wokwi.com` (see [`firmware-esp32/README.md`](./firmware-esp32/README.md)).
2. Point out **`vending-04` (Amir Temur Square)** automatically appearing as a **4th marker** on the Tashkent map and a **4th fleet card** — zero backend or frontend changes needed!
3. **Interact with physical/virtual hardware sensors in Wokwi:**
   - **Drag the Slide Potentiometer right (> 55%)** -> TDS climbs above `80 ppm` -> ESP32 **Red LED turns ON** -> `HIGH_TDS` alert arrives on Dashboard & Telegram!
   - **Drag the HC-SR04 Ultrasonic slider** -> watch `vending-04`'s water level bar move in real time on the dashboard!
   - **Click the blue Pushbutton** -> Green LED blinks, `liters_sold` increases by `5.0 L`, and **Total Fleet Revenue** increases by `+2,500 UZS`!
   - **Click `Lock` on `vending-04` from the React Dashboard** -> ESP32 switches **Green LED OFF / Red LED ON** and returns an `EXECUTED` ACK!

---

### Scene 6 — Swagger / OpenAPI Interactive API Docs

1. Switch to **[http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)**.
2. Show the auto-generated **"Smart Water Vending IoT Telemetry API"** specification.
3. Expand **`GET /api/devices/{deviceId}/analytics`** -> click **Try it out** -> enter `vending-01` -> **Execute**:
   - Point out `consumptionRateLitersPerHour`, `estimatedHoursRemaining`, `dailyRevenueUzs`, and `bufferedRecordsCount`.
4. Expand **`GET /api/devices/{deviceId}/commands`** -> show the persisted UUID `commandId` records with `EXECUTED` timestamps.

---

## Quick Q&A Cheat Sheet

- **Q: How does this prove real hardware readiness without physical sensors on stage?**
  - *A:* `vending-04` runs genuine Arduino C++ ESP32 firmware (`WiFi.h`, `PubSubClient`, `DHT`, `HC-SR04`, ADC1 potentiometer) authenticating with its own per-device MQTT ACL (`vending-04`). Flashing the exact same `sketch.ino` onto a physical ESP32 board works identically.
- **Q: How does the depletion forecast handle tank refills?**
  - *A:* `DeviceAnalyticsService` computes consumption deltas across the last 15 telemetry samples and explicitly skips intervals where `currWaterLevel > prevWaterLevel` (refill jumps), returning `null` if a machine is locked, offline, or has insufficient data.
- **Q: What happens if a machine loses Wi-Fi for 10 minutes?**
  - *A:* The device's local SQLite buffer stores up to 200 telemetry points with original UTC timestamps and replays them chronologically with `"buffered": true` on reconnect; the backend persists every point and updates the chart without gaps.
