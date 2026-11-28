# Hybrid Virtual ESP32 Node (`vending-04`) — Wokwi Firmware

This directory contains a complete **ESP32 DevKit v1** Wokwi simulation project (`vending-04` at **Amir Temur Square, Tashkent — `41.3111, 69.2797`**) that speaks the exact same authenticated MQTT contract ([`../MQTT_CONTRACT.md`](../MQTT_CONTRACT.md)) as our Docker Python simulators.

Because the backend, PostgreSQL database, React Leaflet dashboard, and Telegram bot are completely decoupled via MQTT, **`vending-04` joins the live fleet with zero backend or frontend changes**.

---

## Circuit Wiring (`diagram.json`)

| Component | ESP32 Pin(s) | Simulated Role |
| :--- | :--- | :--- |
| **HC-SR04 Ultrasonic** | `TRIG=GPIO5`, `ECHO=GPIO18`, `VCC=VIN` | Water tank level (`10 cm` = 100%, `200 cm` = 0%) |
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

4. **Confirm `MQTT_HOST` in `sketch.ino`** is set to:
   ```cpp
   const char* MQTT_HOST = "host.wokwi.internal";
   const uint16_t MQTT_PORT = 1883;
   const char* MQTT_USER = "vending-04";
   const char* MQTT_PASS = "device_secret";
   ```

5. **Run in VS Code:** Open Command Palette (`Cmd/Ctrl+Shift+P`) -> **`Wokwi: Start Simulator`**.
   - Within ~5 seconds, `vending-04` authenticates to your local Mosquitto broker, appears on the **Amir Temur Square** marker at [http://localhost:3000](http://localhost:3000), and accepts `LOCK`, `UNLOCK`, `REFILL`, and `REBOOT` commands with live ACKs!

---

## Option B: Browser-Based `wokwi.com` Demo via Cloud MQTT Broker (EMQX Cloud / HiveMQ)

Because `wokwi.com` in the browser runs in Wokwi's cloud and cannot reach `localhost:1883` directly without a tunnel/gateway, you can use a free cloud MQTT broker (such as **EMQX Cloud Serverless** or **HiveMQ Cloud**) or expose your local broker via a TCP tunnel (e.g. `ngrok tcp 1883`):

1. **Create a new ESP32 Arduino project** on [wokwi.com](https://wokwi.com/projects/new/esp32).
2. Copy the contents of:
   - `sketch.ino` -> `sketch.ino` tab
   - `diagram.json` -> `diagram.json` tab
   - `libraries.txt` -> `libraries.txt` tab (Wokwi installs `PubSubClient`, `ArduinoJson`, `DHT sensor library`, and `Adafruit Unified Sensor` automatically)
3. **Update `MQTT_HOST`, `MQTT_PORT`, `MQTT_USER`, `MQTT_PASS`** at the top of `sketch.ino`:
   - **Using ngrok TCP tunnel to your local Docker Mosquitto** *(easiest for keeping local auth & ACLs)*:
     ```bash
     ngrok tcp 1883
     # Example output: Forwarding tcp://0.tcp.eu.ngrok.io:14321 -> localhost:1883
     ```
     Set `MQTT_HOST = "0.tcp.eu.ngrok.io"` and `MQTT_PORT = 14321` in `sketch.ino` (keep `vending-04` / `device_secret`).
   - **Using EMQX Cloud Serverless**:
     Set `MQTT_HOST`, `MQTT_PORT`, `MQTT_USER`, `MQTT_PASS` in `sketch.ino`, AND point `MQTT_HOST` / `MQTT_PORT` / credentials in your root `.env` to the same EMQX Cloud broker.
4. Click **Start Simulation** on wokwi.com!

---

## Interactive Demo Actions Inside Wokwi

- **Drag the Slide Potentiometer right (> 55%)** -> TDS jumps above `80 ppm` -> ESP32 **Red LED** lights up -> Spring Boot triggers **`HIGH_TDS`** alert -> appears on Dashboard & Telegram!
- **Drag the HC-SR04 distance slider > 175 cm** -> water level drops below `15%` -> triggers **`LOW_WATER`** alert on Dashboard & Telegram!
- **Press the blue Pushbutton** -> Green LED blinks, `liters_sold` increments by `5.0 L`, and **Total Fleet Revenue (+2,500 UZS)** updates live on the dashboard!
- **Click `Lock` on `vending-04` in the React Dashboard** -> ESP32 prints `[CMD] Received ... LOCK`, switches **Green LED OFF / Red LED ON**, and returns an `EXECUTED` ACK to `/topic/acks`!
