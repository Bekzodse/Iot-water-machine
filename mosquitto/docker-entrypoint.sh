#!/bin/sh
set -eu

PASSWD_FILE="/mosquitto/config/passwd"
ACL_FILE="/mosquitto/config/acl"

BACKEND_USER="${MQTT_BACKEND_USERNAME:-backend}"
BOT_USER="${MQTT_BOT_USERNAME:-telegram_bot}"
DEVICE_PASS="${MQTT_DEVICE_PASSWORD:-device_secret}"

# Generate fresh bcrypt-hashed Mosquitto password file from environment variables
mosquitto_passwd -c -b "$PASSWD_FILE" "$BACKEND_USER" "${MQTT_BACKEND_PASSWORD:-backend_secret}"
mosquitto_passwd -b "$PASSWD_FILE" "$BOT_USER" "${MQTT_BOT_PASSWORD:-bot_secret}"

DEVICE_USERS="vending-01 vending-02 vending-03 vending-04"
for device_user in $DEVICE_USERS; do
  mosquitto_passwd -b "$PASSWD_FILE" "$device_user" "$DEVICE_PASS"
done

# Optional comma-separated extra device usernames (e.g. MQTT_EXTRA_DEVICES=vending-05,esp32-01)
EXTRA_USERS=""
if [ -n "${MQTT_EXTRA_DEVICES:-}" ]; then
  OLD_IFS="$IFS"
  IFS=","
  for extra_dev in $MQTT_EXTRA_DEVICES; do
    dev_trimmed=$(echo "$extra_dev" | tr -d '[:space:]')
    if [ -n "$dev_trimmed" ]; then
      mosquitto_passwd -b "$PASSWD_FILE" "$dev_trimmed" "$DEVICE_PASS"
      EXTRA_USERS="$EXTRA_USERS $dev_trimmed"
    fi
  done
  IFS="$OLD_IFS"
fi

# Generate least-privilege ACL dynamically from configured usernames (zero write rights for telegram_bot)
{
  echo "# Auto-generated Mosquitto Topic-Level ACL"
  echo "user ${BACKEND_USER}"
  echo "topic readwrite vending/#"
  echo "topic read \$SYS/broker/version"
  echo ""
  echo "user ${BOT_USER}"
  echo "topic read vending/+/alert"
  echo ""
  for dev in $DEVICE_USERS $EXTRA_USERS; do
    echo "user ${dev}"
    echo "topic write vending/${dev}/telemetry"
    echo "topic write vending/${dev}/status"
    echo "topic write vending/${dev}/ack"
    echo "topic read vending/${dev}/command"
    echo ""
  done
} > "$ACL_FILE"

chown -R mosquitto:mosquitto /mosquitto/data /mosquitto/log
chown mosquitto:mosquitto "$PASSWD_FILE" "$ACL_FILE"
chmod 0600 "$PASSWD_FILE" "$ACL_FILE"

# Optional MQTT Bridge for browser-based Wokwi ESP32 (vending-04) via public broker.emqx.io
CONF_D="/mosquitto/config/conf.d"
BRIDGE_FILE="$CONF_D/wokwi-bridge.conf"
mkdir -p "$CONF_D"
rm -f "$BRIDGE_FILE"

if [ "${WOKWI_BRIDGE_ENABLED:-true}" = "true" ]; then
  BRIDGE_HOST="${WOKWI_BRIDGE_HOST:-broker.emqx.io:1883}"
  BRIDGE_PREFIX="${WOKWI_BRIDGE_PREFIX:-bekzod-water-iot-04}"
  RAND_HEX=$(od -An -tx1 -N4 /dev/urandom | tr -d ' \n')
  cat > "$BRIDGE_FILE" <<EOF
connection wokwi-emqx-bridge
address ${BRIDGE_HOST}
remote_clientid bridge-${BRIDGE_PREFIX}-${RAND_HEX}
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
  echo "[mosquitto-init] Enabled Wokwi ESP32 bridge -> ${BRIDGE_HOST} (prefix=${BRIDGE_PREFIX}, id=bridge-${BRIDGE_PREFIX}-${RAND_HEX})"
fi

echo "[mosquitto-init] Generated credentials & least-privilege ACL (allow_anonymous=false)"
exec /usr/sbin/mosquitto -c /mosquitto/config/mosquitto.conf
