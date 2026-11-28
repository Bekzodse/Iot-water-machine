/*
 * Smart Water Vending Telemetry System — Hybrid Virtual ESP32 Node (vending-04)
 *
 * Compatible with Wokwi (browser & VS Code Wokwi extension) and real ESP32 DevKit v1 hardware.
 * Speaks the exact canonical MQTT contract in MQTT_CONTRACT.md so it drops into the
 * Spring Boot backend, React Leaflet Map (Amir Temur Square), and Telegram Bot seamlessly.
 *
 * Wiring (matches diagram.json):
 *   - HC-SR04 Ultrasonic : TRIG=GPIO5,  ECHO=GPIO18  (Water level 0–100%; use 5V->3.3V divider on real hardware)
 *   - DHT22 Sensor       : SDA=GPIO15                (Water temperature °C)
 *   - Slide Potentiometer: SIG=GPIO34 (ADC1 Wi-Fi safe) (TDS 0–150 ppm)
 *   - Green LED          : GPIO25                    (Active / Dispensing)
 *   - Red LED            : GPIO26                    (Locked / Alert)
 *   - Pushbutton         : GPIO27 (INPUT_PULLUP)     (Short press = dispense 5L; long press >=1.5s = local refill)
 */

#include <WiFi.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include <DHT.h>
#include <time.h>

// =============================================================================
// Configuration
// =============================================================================
const char* WIFI_SSID = "Wokwi-GUEST";
const char* WIFI_PASS = "";

// Set to 1 for free browser wokwi.com (connects via Mosquitto Bridge on broker.emqx.io — zero setup!)
// Set to 0 for local VS Code Wokwi IoT Gateway or real ESP32 on LAN (direct auth to local Mosquitto)
#define USE_WOKWI_CLOUD_BRIDGE 1

#if USE_WOKWI_CLOUD_BRIDGE
const char* MQTT_HOST = "broker.emqx.io";
const uint16_t MQTT_PORT = 1883;
const char* MQTT_USER = nullptr;
const char* MQTT_PASS = nullptr;

// Must match WOKWI_BRIDGE_PREFIX in docker-compose.yml / .env
const char* TOPIC_TELEMETRY = "bekzod-water-iot-04/vending/vending-04/telemetry";
const char* TOPIC_STATUS    = "bekzod-water-iot-04/vending/vending-04/status";
const char* TOPIC_COMMAND   = "bekzod-water-iot-04/vending/vending-04/command";
const char* TOPIC_ACK       = "bekzod-water-iot-04/vending/vending-04/ack";
#else
const char* MQTT_HOST = "host.wokwi.internal";
const uint16_t MQTT_PORT = 1883;
const char* MQTT_USER = "vending-04";
const char* MQTT_PASS = "device_secret";

const char* TOPIC_TELEMETRY = "vending/vending-04/telemetry";
const char* TOPIC_STATUS    = "vending/vending-04/status";
const char* TOPIC_COMMAND   = "vending/vending-04/command";
const char* TOPIC_ACK       = "vending/vending-04/ack";
#endif

const char* DEVICE_ID = "vending-04";
const double DEVICE_LAT = 41.3111;  // Amir Temur Square, Tashkent
const double DEVICE_LNG = 69.2797;

// Pin definitions
constexpr int PIN_TRIG      = 5;
constexpr int PIN_ECHO      = 18;
constexpr int PIN_DHT       = 15;
constexpr int PIN_TDS_POT   = 34;  // ADC1 channel (safe alongside Wi-Fi)
constexpr int PIN_LED_GREEN = 25;
constexpr int PIN_LED_RED   = 26;
constexpr int PIN_BUTTON    = 27;

constexpr uint8_t DHT_TYPE = DHT22;

// Tank geometry for HC-SR04 mapping (cm from top sensor to water surface)
constexpr float TANK_FULL_CM  = 10.0f;   // <= 10 cm -> 100% full
constexpr float TANK_EMPTY_CM = 200.0f;  // >= 200 cm -> 0% empty

// Timings
constexpr unsigned long TELEMETRY_INTERVAL_MS = 5000;
constexpr unsigned long REBOOT_PAUSE_MS       = 5000;
constexpr unsigned long DROP_DURATION_MS      = 20000;
constexpr unsigned long DEBOUNCE_MS           = 50;
constexpr unsigned long LONG_PRESS_MS         = 1500;
constexpr int RAM_BUFFER_CAPACITY             = 12;

// =============================================================================
// Global State
// =============================================================================
WiFiClient wifiClient;
PubSubClient mqttClient(wifiClient);
DHT dht(PIN_DHT, DHT_TYPE);

bool isLocked = false;
bool isRebooting = false;
bool isNetworkDropped = false;
unsigned long rebootStartedAt = 0;
unsigned long dropStartedAt = 0;
unsigned long bootMillis = 0;
unsigned long lastTelemetryAt = 0;
unsigned long lastReconnectAttemptAt = 0;
bool firstMqttAttempt = true;

// Simulated dispensing & refill state
float litersSold = 0.0f;
bool refillOverrideActive = false;
float lastUltrasonicCm = -1.0f;

// DHT22 transient NaN debounce
float lastValidTempC = 14.2f;
int consecutiveDhtNaN = 0;

// Fault injection support (from Dashboard Fault Injection Drawer)
int tdsSpikeCyclesLeft = 0;
int sensorFaultCyclesLeft = 0;

// Lightweight in-RAM Store-and-Forward ring buffer for SIMULATE_DROP / outages
String ramBuffer[RAM_BUFFER_CAPACITY];
int ramBufHead = 0;
int ramBufCount = 0;

// Button debounce state
bool lastButtonReading = HIGH;
bool buttonPressed = false;
unsigned long buttonPressStartedAt = 0;
unsigned long lastDebounceAt = 0;

// =============================================================================
// Helper Functions
// =============================================================================
String getIsoUtcTimestamp() {
  struct tm timeinfo;
  if (getLocalTime(&timeinfo, 10)) {
    char buf[25];
    strftime(buf, sizeof(buf), "%Y-%m-%dT%H:%M:%SZ", &timeinfo);
    return String(buf);
  }
  return "";
}

float readUltrasonicCm() {
  digitalWrite(PIN_TRIG, LOW);
  delayMicroseconds(2);
  digitalWrite(PIN_TRIG, HIGH);
  delayMicroseconds(10);
  digitalWrite(PIN_TRIG, LOW);

  unsigned long duration = pulseIn(PIN_ECHO, HIGH, 30000UL);
  if (duration == 0) {
    return 60.0f;  // fallback mid-tank reading if pulse timed out
  }
  return (duration * 0.0343f) / 2.0f;
}

float computeWaterLevelPct(float distanceCm) {
  // If user moves the Wokwi ultrasonic slider significantly, clear REFILL override
  if (refillOverrideActive && lastUltrasonicCm >= 0.0f && fabsf(distanceCm - lastUltrasonicCm) > 5.0f) {
    refillOverrideActive = false;
  }
  lastUltrasonicCm = distanceCm;

  if (refillOverrideActive) {
    return 100.0f;
  }

  float pct = (TANK_EMPTY_CM - distanceCm) / (TANK_EMPTY_CM - TANK_FULL_CM) * 100.0f;
  if (pct < 0.0f) pct = 0.0f;
  if (pct > 100.0f) pct = 100.0f;
  return roundf(pct * 10.0f) / 10.0f;
}

float readTdsPpm() {
  if (tdsSpikeCyclesLeft > 0) {
    tdsSpikeCyclesLeft--;
    return 135.0f + (float)(random(0, 150)) / 10.0f;  // 135.0 - 150.0 ppm
  }
  int raw = analogRead(PIN_TDS_POT);  // 0 .. 4095
  float ppm = (raw / 4095.0f) * 150.0f;
  return roundf(ppm * 10.0f) / 10.0f;
}

void updateStatusLeds(float waterLevel, float tds, bool sensorError) {
  bool alertActive = (waterLevel < 15.0f) || (tds > 80.0f) || sensorError;
  if (!mqttClient.connected() || isRebooting || isNetworkDropped) {
    digitalWrite(PIN_LED_GREEN, LOW);
    digitalWrite(PIN_LED_RED, HIGH);
    return;
  }

  if (isLocked || alertActive) {
    digitalWrite(PIN_LED_RED, HIGH);
    digitalWrite(PIN_LED_GREEN, isLocked ? LOW : HIGH);
  } else {
    digitalWrite(PIN_LED_RED, LOW);
    digitalWrite(PIN_LED_GREEN, HIGH);
  }
}

void blinkLed(int pin, int times, int delayMs) {
  int original = digitalRead(pin);
  for (int i = 0; i < times; i++) {
    digitalWrite(pin, LOW);
    delay(delayMs);
    digitalWrite(pin, HIGH);
    delay(delayMs);
  }
  digitalWrite(pin, original);
}

void enqueueRamBuffer(const String& payloadJson) {
  int tail = (ramBufHead + ramBufCount) % RAM_BUFFER_CAPACITY;
  ramBuffer[tail] = payloadJson;
  if (ramBufCount < RAM_BUFFER_CAPACITY) {
    ramBufCount++;
  } else {
    ramBufHead = (ramBufHead + 1) % RAM_BUFFER_CAPACITY;
  }
  Serial.printf("[BUFFER] Stored offline telemetry in RAM (%d/%d)\n", ramBufCount, RAM_BUFFER_CAPACITY);
}

void flushRamBuffer() {
  if (ramBufCount == 0 || !mqttClient.connected()) return;
  Serial.printf("[BUFFER] Flushing %d buffered record(s) in chronological order...\n", ramBufCount);
  while (ramBufCount > 0 && mqttClient.connected()) {
    String& item = ramBuffer[ramBufHead];
    bool ok = mqttClient.publish(TOPIC_TELEMETRY, item.c_str(), false);
    if (!ok) {
      Serial.println("[BUFFER] Publish failed mid-flush; will retry");
      break;
    }
    Serial.printf("[BUFFER] FLUSHED -> %s\n", item.c_str());
    ramBufHead = (ramBufHead + 1) % RAM_BUFFER_CAPACITY;
    ramBufCount--;
    mqttClient.loop();
    delay(50);
  }
}

// =============================================================================
// MQTT Publishing: Telemetry & Closed-Loop Command ACK
// =============================================================================
void publishAck(const String& commandId, const String& action, const char* status, const char* message) {
#if ARDUINOJSON_VERSION_MAJOR >= 7
  JsonDocument doc;
#else
  StaticJsonDocument<512> doc;
#endif
  doc["command_id"] = commandId;
  doc["device_id"] = DEVICE_ID;
  doc["action"] = action;
  doc["status"] = status;
  doc["message"] = message;

  String ts = getIsoUtcTimestamp();
  if (ts.length() > 0) {
    doc["timestamp"] = ts;
  }

  char buffer[512];
  size_t len = serializeJson(doc, buffer, sizeof(buffer));
  if (len == 0 || len >= sizeof(buffer)) {
    Serial.println("[ACK] Serialization truncated — aborting publish");
    return;
  }

  bool ok = mqttClient.publish(TOPIC_ACK, buffer, false);
  Serial.printf("[ACK] %s -> %s (%s)\n", ok ? "SENT" : "FAIL", buffer, TOPIC_ACK);
}

void publishTelemetry() {
  if (isRebooting) {
    return;
  }

  float distanceCm = readUltrasonicCm();
  float waterLevel = computeWaterLevelPct(distanceCm);
  float tds = readTdsPpm();
  float temp = dht.readTemperature();
  if (isnan(temp)) {
    delay(40);
    temp = dht.readTemperature();
  }

  bool sensorError = false;
  if (sensorFaultCyclesLeft > 0) {
    sensorFaultCyclesLeft--;
    sensorError = true;
    temp = -99.0f;
  } else if (isnan(temp)) {
    consecutiveDhtNaN++;
    if (consecutiveDhtNaN >= 2) {
      sensorError = true;
      temp = -99.0f;
    } else {
      temp = lastValidTempC;
    }
  } else {
    consecutiveDhtNaN = 0;
    temp = roundf(temp * 10.0f) / 10.0f;
    lastValidTempC = temp;
  }

  updateStatusLeds(waterLevel, tds, sensorError);

  bool offlineMode = !mqttClient.connected() || isNetworkDropped;

#if ARDUINOJSON_VERSION_MAJOR >= 7
  JsonDocument doc;
#else
  StaticJsonDocument<512> doc;
#endif
  doc["device_id"] = DEVICE_ID;
  doc["water_level"] = waterLevel;
  doc["tds"] = tds;
  doc["temperature"] = temp;
  doc["liters_sold"] = roundf(litersSold * 10.0f) / 10.0f;
  doc["locked"] = isLocked;
  doc["uptime_sec"] = (millis() - bootMillis) / 1000UL;
  doc["sensor_error"] = sensorError;
  doc["buffered"] = offlineMode;
  doc["lat"] = DEVICE_LAT;
  doc["lng"] = DEVICE_LNG;

  String ts = getIsoUtcTimestamp();
  if (ts.length() > 0) {
    doc["timestamp"] = ts;
  }

  char payload[512];
  size_t len = serializeJson(doc, payload, sizeof(payload));
  if (len == 0 || len >= sizeof(payload)) {
    Serial.println("[TELEMETRY] Serialization truncated — aborting publish");
    return;
  }

  if (offlineMode) {
    enqueueRamBuffer(String(payload));
    return;
  }

  bool ok = mqttClient.publish(TOPIC_TELEMETRY, payload, false);
  if (!ok) {
    doc["buffered"] = true;
    serializeJson(doc, payload, sizeof(payload));
    enqueueRamBuffer(String(payload));
    Serial.println("[TELEMETRY] Publish failed -> buffered in RAM");
  } else {
    Serial.printf("[TELEMETRY] PUB -> %s\n", payload);
  }
}

// =============================================================================
// Incoming Command Handler
// =============================================================================
void onMqttMessage(char* topic, byte* payload, unsigned int length) {
  String raw;
  raw.reserve(length + 1);
  for (unsigned int i = 0; i < length; i++) {
    raw += static_cast<char>(payload[i]);
  }
  Serial.printf("[CMD] Received on %s: %s\n", topic, raw.c_str());

#if ARDUINOJSON_VERSION_MAJOR >= 7
  JsonDocument doc;
#else
  StaticJsonDocument<512> doc;
#endif
  DeserializationError err = deserializeJson(doc, raw);
  if (err) {
    Serial.printf("[CMD] Invalid JSON: %s\n", err.c_str());
    return;
  }

  const char* rawCmdId = doc["command_id"];
  String commandId = (rawCmdId != nullptr && rawCmdId[0] != '\0')
      ? String(rawCmdId)
      : (String("esp32-") + String(millis()));
  const char* rawAction = doc["action"];
  String action = rawAction != nullptr ? String(rawAction) : "";
  action.trim();
  action.toUpperCase();

  if (action == "LOCK") {
    isLocked = true;
    publishAck(commandId, action, "EXECUTED", "ESP32 solenoid valve locked; Red LED ON");
    publishTelemetry();
  } else if (action == "UNLOCK") {
    isLocked = false;
    publishAck(commandId, action, "EXECUTED", "ESP32 solenoid valve unlocked; Green LED ON");
    publishTelemetry();
  } else if (action == "REFILL") {
    refillOverrideActive = true;
    publishAck(commandId, action, "EXECUTED", "ESP32 tank refilled to 100.0%");
    publishTelemetry();
  } else if (action == "REBOOT") {
    if (isRebooting) {
      publishAck(commandId, action, "FAILED", "ESP32 reboot already in progress");
      return;
    }
    isRebooting = true;
    rebootStartedAt = millis();
    publishAck(commandId, action, "EXECUTED", "ESP32 reboot initiated (5s pause)");
    mqttClient.publish(TOPIC_STATUS, "OFFLINE", true);
    digitalWrite(PIN_LED_GREEN, LOW);
    digitalWrite(PIN_LED_RED, HIGH);
    Serial.println("[REBOOT] Published OFFLINE; pausing telemetry for 5 seconds...");
  } else if (action == "SIMULATE_TDS_SPIKE") {
    tdsSpikeCyclesLeft = 3;
    publishAck(commandId, action, "EXECUTED", "ESP32 TDS spike (135-150 ppm) scheduled for 3 cycles");
  } else if (action == "SIMULATE_SENSOR_FAULT") {
    sensorFaultCyclesLeft = 2;
    publishAck(commandId, action, "EXECUTED", "ESP32 sensor fault (-99C) scheduled for 2 cycles");
  } else if (action == "SIMULATE_DROP") {
    if (isNetworkDropped) {
      publishAck(commandId, action, "FAILED", "ESP32 network drop already in progress");
      return;
    }
    isNetworkDropped = true;
    dropStartedAt = millis();
    publishAck(commandId, action, "EXECUTED", "ESP32 simulating 20s disconnect with RAM store-and-forward");
    mqttClient.publish(TOPIC_STATUS, "OFFLINE", true);
    mqttClient.loop();
    delay(100);
    mqttClient.disconnect();
    digitalWrite(PIN_LED_GREEN, LOW);
    digitalWrite(PIN_LED_RED, HIGH);
    Serial.println("[DROP] Disconnected for 20s; buffering telemetry in RAM...");
  } else {
    publishAck(commandId, action, "FAILED", "Unsupported command action on ESP32 node");
  }
}

// =============================================================================
// Wi-Fi & MQTT Connectivity
// =============================================================================
void connectWifi() {
  if (WiFi.status() == WL_CONNECTED) return;

  digitalWrite(PIN_LED_GREEN, LOW);
  digitalWrite(PIN_LED_RED, HIGH);

  Serial.printf("[WIFI] Connecting to %s", WIFI_SSID);
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASS);

  unsigned long startAttempt = millis();
  while (WiFi.status() != WL_CONNECTED) {
    delay(300);
    Serial.print(".");
    if (millis() - startAttempt > 15000) {
      Serial.println("\n[WIFI] Retry timeout — restarting WiFi.begin()");
      WiFi.disconnect(true);
      WiFi.begin(WIFI_SSID, WIFI_PASS);
      startAttempt = millis();
    }
  }
  Serial.printf("\n[WIFI] Connected! IP=%s\n", WiFi.localIP().toString().c_str());

  // Sync UTC clock via NTP for ISO-8601 timestamps
  configTime(0, 0, "pool.ntp.org", "time.nist.gov");
}

void ensureMqttConnected() {
  if (mqttClient.connected() || isNetworkDropped) return;

  unsigned long now = millis();
  if (!firstMqttAttempt && (now - lastReconnectAttemptAt < 3000)) return;
  firstMqttAttempt = false;
  lastReconnectAttemptAt = now;

  String clientId = String("esp32-bekzod-04-") + String((uint32_t)esp_random(), HEX);
  Serial.printf("[MQTT] Connecting to %s:%u as client '%s' (LWT=%s)...\n",
                MQTT_HOST, MQTT_PORT, clientId.c_str(), TOPIC_STATUS);

  // Configure LWT on connect: topic=<status>, QoS=1, retain=true, payload="OFFLINE"
  bool connected;
  if (MQTT_USER != nullptr) {
    connected = mqttClient.connect(
        clientId.c_str(),
        MQTT_USER,
        MQTT_PASS,
        TOPIC_STATUS,
        1,
        true,
        "OFFLINE"
    );
  } else {
    connected = mqttClient.connect(
        clientId.c_str(),
        TOPIC_STATUS,
        1,
        true,
        "OFFLINE"
    );
  }

  if (connected) {
    Serial.println("[MQTT] Connected & authenticated!");
    mqttClient.subscribe(TOPIC_COMMAND, 1);
    if (!isRebooting) {
      mqttClient.publish(TOPIC_STATUS, "ONLINE", true);
      Serial.printf("[MQTT] Subscribed to %s and published retained ONLINE\n", TOPIC_COMMAND);
      flushRamBuffer();
      publishTelemetry();
      lastTelemetryAt = millis();
    }
  } else {
    Serial.printf("[MQTT] Connect failed (rc=%d). Retrying in 3s...\n", mqttClient.state());
    digitalWrite(PIN_LED_GREEN, LOW);
    digitalWrite(PIN_LED_RED, HIGH);
  }
}

// =============================================================================
// Local Pushbutton Interaction (Short Press = Dispense 5L, Long Press = Refill)
// =============================================================================
void pollPushbutton() {
  bool reading = digitalRead(PIN_BUTTON);
  unsigned long now = millis();

  if (reading != lastButtonReading) {
    lastDebounceAt = now;
    lastButtonReading = reading;
  }

  if ((now - lastDebounceAt) > DEBOUNCE_MS) {
    if (reading == LOW && !buttonPressed) {
      buttonPressed = true;
      buttonPressStartedAt = now;
    } else if (reading == HIGH && buttonPressed) {
      buttonPressed = false;
      unsigned long heldMs = now - buttonPressStartedAt;

      if (heldMs >= LONG_PRESS_MS) {
        refillOverrideActive = true;
        Serial.println("[BTN] Long press -> Local tank REFILL (100%)");
        blinkLed(PIN_LED_GREEN, 3, 100);
        publishTelemetry();
      } else if (isLocked) {
        Serial.println("[BTN] Dispense blocked — machine is LOCKED!");
        blinkLed(PIN_LED_RED, 2, 120);
      } else {
        float waterLevel = computeWaterLevelPct(readUltrasonicCm());
        if (waterLevel > 0.0f) {
          litersSold += 5.0f;
          Serial.printf("[BTN] Customer dispensed 5.0L! Total sold = %.1fL\n", litersSold);
          blinkLed(PIN_LED_GREEN, 2, 100);
          publishTelemetry();
        } else {
          Serial.println("[BTN] Tank empty — cannot dispense!");
          blinkLed(PIN_LED_RED, 2, 120);
        }
      }
    }
  }
}

// =============================================================================
// Arduino Entry Points
// =============================================================================
void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\n=== Smart Water Vending ESP32 Node (vending-04) ===");

  pinMode(PIN_TRIG, OUTPUT);
  pinMode(PIN_ECHO, INPUT);
  pinMode(PIN_TDS_POT, INPUT);
  pinMode(PIN_LED_GREEN, OUTPUT);
  pinMode(PIN_LED_RED, OUTPUT);
  pinMode(PIN_BUTTON, INPUT_PULLUP);

  digitalWrite(PIN_LED_GREEN, LOW);
  digitalWrite(PIN_LED_RED, HIGH);

  dht.begin();
  bootMillis = millis();

  connectWifi();

  mqttClient.setServer(MQTT_HOST, MQTT_PORT);
  mqttClient.setBufferSize(1024);  // Required for full JSON telemetry payloads (>256 bytes)
  mqttClient.setKeepAlive(15);     // Fast LWT detection on disconnect
  mqttClient.setCallback(onMqttMessage);
}

void loop() {
  if (WiFi.status() != WL_CONNECTED) {
    connectWifi();
  }

  unsigned long now = millis();

  // Resume MQTT after simulated 20s network drop
  if (isNetworkDropped && (now - dropStartedAt >= DROP_DURATION_MS)) {
    isNetworkDropped = false;
    firstMqttAttempt = true;
    Serial.println("[DROP] Network restored — reconnecting MQTT and flushing RAM buffer...");
  }

  ensureMqttConnected();
  if (mqttClient.connected()) {
    mqttClient.loop();
  }

  // Handle simulated 5-second remote reboot
  if (isRebooting) {
    if (now - rebootStartedAt >= REBOOT_PAUSE_MS) {
      isRebooting = false;
      bootMillis = now;
      mqttClient.publish(TOPIC_STATUS, "ONLINE", true);
      Serial.println("[REBOOT] Complete — uptime_sec reset to 0, published ONLINE");
      publishTelemetry();
      lastTelemetryAt = now;
    }
    return;
  }

  pollPushbutton();

  if (now - lastTelemetryAt >= TELEMETRY_INTERVAL_MS) {
    lastTelemetryAt = now;
    publishTelemetry();
  }
}
