# Hybrid Virtual ESP32 Node (`vending-04`) — Wokwi Firmware

This directory contains a complete **ESP32 DevKit v1** Wokwi simulation project (`vending-04` at **Amir Temur Square, Tashkent — `41.3111, 69.2797`**) that speaks the exact same authenticated MQTT contract ([`../MQTT_CONTRACT.md`](../MQTT_CONTRACT.md)) as our Docker Python simulators.

Because the backend, PostgreSQL database, React Leaflet dashboard, and Telegram bot are completely decoupled via MQTT, **`vending-04` joins the live fleet with zero backend or frontend changes**.

---

## Circuit Wiring (`diagram.json`)

| Component | ESP32 Pin(s) | Simulated Role |
| :--- | :--- | :--- |
| **HC-SR04 Ultrasonic** | `TRIG=GPIO5`, `ECHO=GPIO18`, `VCC=VIN` *(add 5V→3.3V divider on physical ESP32)* | Water tank level (`10 cm` = 100%, `200 cm` = 0%) |
| **DHT22 Sensor** | `SDA=GPIO15`, `VCC=3V3` | Water tank temperature (`°C`) |
| **Slide Potentiometer** | `SIG=GPIO34` *(ADC1 — Wi-Fi safe)*, `VCC=3V3` | TDS water quality (`0–150 ppm`) |
| **Green LED** (+ 220Ω) | `GPIO25` | Active / Operational & Dispensing blink |
| **Red LED** (+ 220Ω) | `GPIO26` | Locked or Active Alert (`water < 15%`, `TDS > 80`, or fault) |
| **Pushbutton** | `GPIO27` (`INPUT_PULLUP`) | **Short press:** dispense `5.0 L`; **Long press (≥ 1.5s):** local refill (`100%`) |

---

## Option A: Local VS Code Wokwi Extension + Local Docker Mosquitto (Recommended)

This option connects the simulated ESP32 directly to your local Docker Compose Mosquitto broker on port `1883` using the **Wokwi IoT Gateway** (`host.wokwi.internal`).

1. **Start the local Docker stack** from the repo root:
   ```bash
   docker compose up -d --build
   ```
   *(Mosquitto automatically provisions the `vending-04` MQTT user with password `device_secret` from `.env` and enforces its per-device ACL.)*

2. **Install the [Wokwi for VS Code](https://marketplace.visualstudio.com/items?itemName=wokwi.wokwi-vscode) extension** and configure the Wokwi IoT Gateway (private gateway) if prompted by the extension.

3. **Compile the sketch** (Arduino CLI or PlatformIO) into `firmware-esp32/build/`:
   ```bash
   cd firmware-esp32
   arduino-cli core install esp32:esp32
   arduino-cli lib install "PubSubClient" "ArduinoJson" "DHT sensor library" "Adafruit Unified Sensor"
   arduino-cli compile --fqbn esp32:esp32:esp32 --output-dir build sketch.ino
   ```

4. **Set `#define USE_WOKWI_CLOUD_BRIDGE 0` in `sketch.ino`** so `MQTT_HOST` uses:
   ```cpp
   #define USE_WOKWI_CLOUD_BRIDGE 0
   const char* MQTT_HOST = "host.wokwi.internal";
   const uint16_t MQTT_PORT = 1883;
   const char* MQTT_USER = "vending-04";
   const char* MQTT_PASS = "device_secret";
   ```

5. **Run in VS Code:** Open Command Palette (`Cmd/Ctrl+Shift+P`) -> **`Wokwi: Start Simulator`**.
   - Within ~5 seconds, `vending-04` authenticates to your local Mosquitto broker, appears on the **Amir Temur Square** marker at [http://localhost:3000](http://localhost:3000), and accepts `LOCK`, `UNLOCK`, `REFILL`, and `REBOOT` commands with live ACKs!

---

## Option B: Free Browser-Based `wokwi.com` Demo via Built-in Mosquitto Bridge (Fastest — Zero Setup!)

Our local Docker Mosquitto automatically bridges `vending-04` to `broker.emqx.io:1883` under the unique namespace `bekzod-water-iot-04/vending/vending-04/*` (`WOKWI_BRIDGE_ENABLED=true` in `docker-compose.yml`), so **`sketch.ino` works out-of-the-box on `wokwi.com` with ZERO ngrok or paid license**:

1. Open [https://wokwi.com/projects/new/esp32](https://wokwi.com/projects/new/esp32) in your browser.
2. Copy-paste 3 files into the matching tabs on `wokwi.com`:
   - `firmware-esp32/sketch.ino` -> **`sketch.ino`** tab (`#define USE_WOKWI_CLOUD_BRIDGE 1` is already enabled!)
   - `firmware-esp32/diagram.json` -> **`diagram.json`** tab
   - `firmware-esp32/libraries.txt` -> **`Library Manager`** / **`libraries.txt`** tab
3. Click **Start Simulation (▶)** on `wokwi.com`!
4. Within 5 seconds, **`vending-04` (Amir Temur Square)** appears LIVE on your local dashboard (`http://localhost:3000`, or `http://localhost:${DASHBOARD_PORT}`) and receives commands (`LOCK` / `UNLOCK` / `REFILL` / `REBOOT` / `SIMULATE_DROP`) through the bridge!

*(For Option A — direct local LAN / VS Code Wokwi Gateway without the bridge — set `#define USE_WOKWI_CLOUD_BRIDGE 0` in `sketch.ino`.)*

---

## Interactive Demo Actions Inside Wokwi

- **Drag the Slide Potentiometer right (> 55%)** -> TDS jumps above `80 ppm` -> ESP32 **Red LED** lights up -> Spring Boot triggers **`HIGH_TDS`** alert -> appears on Dashboard & Telegram!
- **Drag the HC-SR04 distance slider > 175 cm** -> water level drops below `15%` -> triggers **`LOW_WATER`** alert on Dashboard & Telegram!
- **Press the blue Pushbutton** -> Green LED blinks, `liters_sold` increments by `5.0 L`, and **Total Fleet Revenue (+2,500 UZS)** updates live on the dashboard!
- **Click `Lock` on `vending-04` in the React Dashboard** -> ESP32 prints `[CMD] Received ... LOCK`, switches **Green LED OFF / Red LED ON**, and returns an `EXECUTED` ACK to `/topic/acks`!
