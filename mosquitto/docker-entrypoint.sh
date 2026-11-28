#!/bin/sh
set -eu

PASSWD_FILE="/mosquitto/config/passwd"
ACL_SRC="/mosquitto/config/acl.src"
ACL_FILE="/mosquitto/config/acl"

# Copy ACL with strict permissions so Mosquitto 2.0.18+ loads it with zero warnings
if [ -f "$ACL_SRC" ]; then
  cp "$ACL_SRC" "$ACL_FILE"
  chown mosquitto:mosquitto "$ACL_FILE"
  chmod 0600 "$ACL_FILE"
fi

# Generate fresh bcrypt-hashed Mosquitto password file from environment variables
mosquitto_passwd -c -b "$PASSWD_FILE" "${MQTT_BACKEND_USERNAME:-backend}" "${MQTT_BACKEND_PASSWORD:-backend_secret}"
mosquitto_passwd -b "$PASSWD_FILE" "${MQTT_BOT_USERNAME:-telegram_bot}" "${MQTT_BOT_PASSWORD:-bot_secret}"

for device_user in vending-01 vending-02 vending-03 vending-04; do
  mosquitto_passwd -b "$PASSWD_FILE" "$device_user" "${MQTT_DEVICE_PASSWORD:-device_secret}"
done

# Optional comma-separated extra device usernames (e.g. MQTT_EXTRA_DEVICES=vending-05,esp32-01)
if [ -n "${MQTT_EXTRA_DEVICES:-}" ]; then
  OLD_IFS="$IFS"
  IFS=","
  for extra_dev in $MQTT_EXTRA_DEVICES; do
    dev_trimmed=$(echo "$extra_dev" | tr -d '[:space:]')
    if [ -n "$dev_trimmed" ]; then
      mosquitto_passwd -b "$PASSWD_FILE" "$dev_trimmed" "${MQTT_DEVICE_PASSWORD:-device_secret}"
    fi
  done
  IFS="$OLD_IFS"
fi

chown -R mosquitto:mosquitto /mosquitto/data /mosquitto/log
chown mosquitto:mosquitto "$PASSWD_FILE"
chmod 0600 "$PASSWD_FILE"

# Optional MQTT Bridge for browser-based Wokwi ESP32 (vending-04) via public broker.emqx.io
CONF_D="/mosquitto/config/conf.d"
BRIDGE_FILE="$CONF_D/wokwi-bridge.conf"
mkdir -p "$CONF_D"
rm -f "$BRIDGE_FILE"

if [ "${WOKWI_BRIDGE_ENABLED:-true}" = "true" ]; then
  BRIDGE_HOST="${WOKWI_BRIDGE_HOST:-broker.emqx.io:1883}"
  BRIDGE_PREFIX="${WOKWI_BRIDGE_PREFIX:-bekzod-water-iot-04}"
  cat > "$BRIDGE_FILE" <<EOF
connection wokwi-emqx-bridge
address ${BRIDGE_HOST}
remote_clientid bridge-${BRIDGE_PREFIX}-local
cleansession true
try_private false
notifications false
bridge_protocol_version mqttv311
keepalive_interval 30
restart_timeout 5

topic telemetry in 1 vending/vending-04/ ${BRIDGE_PREFIX}/vending/vending-04/
topic status in 1 vending/vending-04/ ${BRIDGE_PREFIX}/vending/vending-04/
topic ack in 1 vending/vending-04/ ${BRIDGE_PREFIX}/vending/vending-04/
topic command out 1 vending/vending-04/ ${BRIDGE_PREFIX}/vending/vending-04/
EOF
  chown mosquitto:mosquitto "$BRIDGE_FILE"
  chmod 0600 "$BRIDGE_FILE"
  echo "[mosquitto-init] Enabled Wokwi ESP32 bridge -> ${BRIDGE_HOST} (prefix=${BRIDGE_PREFIX})"
fi

echo "[mosquitto-init] Generated hashed credentials at $PASSWD_FILE (allow_anonymous=false, acl enabled)"
exec /usr/sbin/mosquitto -c /mosquitto/config/mosquitto.conf
