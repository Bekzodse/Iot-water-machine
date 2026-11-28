"""Smart Water Vending Telemetry System — Telegram Alert & Monitoring Bot.

Async service built with aiogram v3 and aiomqtt:
- Subscribes to MQTT `vending/+/alert` and forwards real-time emoji alerts to TELEGRAM_ADMIN_CHAT_ID.
- Exposes admin commands: /status, /lock <device_id>, /unlock <device_id>, /refill <device_id>, /reboot <device_id>.
"""

from __future__ import annotations

import asyncio
import html
import json
import logging
import os
import sys
from typing import Any
from urllib.parse import quote

import aiohttp
import aiomqtt
from aiogram import Bot, Dispatcher, Router
from aiogram.client.default import DefaultBotProperties
from aiogram.enums import ParseMode
from aiogram.exceptions import TelegramUnauthorizedError
from aiogram.filters import Command, CommandObject, CommandStart
from aiogram.types import BotCommand, Message
from aiogram.utils.token import TokenValidationError

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s [%(levelname)s] %(name)s - %(message)s",
)
logger = logging.getLogger("telegram-bot")

PLACEHOLDER_TOKENS = {
    "",
    "your_telegram_bot_token_here",
    "your_bot_token_here",
    "changeme",
}

PLACEHOLDER_CHAT_IDS = {
    "",
    "your_telegram_admin_chat_id_here",
    "your_chat_id_here",
    "changeme",
}

ALERT_META: dict[str, tuple[str, str, str]] = {
    "LOW_WATER": ("💧⚠️", "Low Water Level", "%"),
    "DEVICE_OFFLINE": ("🔴🔌", "Device Offline", ""),
    "HIGH_TDS": ("🧪🚨", "High TDS Water Quality", " ppm"),
    "SENSOR_FAULT": ("🔧🚨", "Sensor Fault", "°C"),
}


def _clean_env(name: str, default: str = "") -> str:
    return os.getenv(name, default).strip()


def _parse_int_env(name: str, default: int) -> int:
    raw = _clean_env(name)
    try:
        return int(raw) if raw else default
    except ValueError:
        return default


def format_alert_message(payload: dict[str, Any], topic_device_id: str) -> str:
    """Format an incoming MQTT alert JSON payload as an emoji-rich HTML message."""
    device_id = str(payload.get("device_id") or topic_device_id)
    alert_type = str(payload.get("type") or "UNKNOWN").upper()
    message_text = str(payload.get("message") or "Alert condition detected.")
    raw_value = payload.get("value")
    timestamp = str(payload.get("timestamp") or "N/A")

    emoji, title, unit = ALERT_META.get(alert_type, ("⚠️", alert_type.replace("_", " ").title(), ""))

    if alert_type == "DEVICE_OFFLINE":
        value_display = "OFFLINE"
    elif isinstance(raw_value, (int, float)):
        value_display = f"{raw_value:.1f}{unit}"
    elif raw_value is not None:
        value_display = f"{raw_value}{unit}"
    else:
        value_display = "N/A"

    return (
        f"{emoji} <b>{html.escape(title)}</b>\n"
        f"━━━━━━━━━━━━━━━━━━\n"
        f"🖥 <b>Device:</b> <code>{html.escape(device_id)}</code>\n"
        f"🏷 <b>Type:</b> <code>{html.escape(alert_type)}</code>\n"
        f"📊 <b>Value:</b> <b>{html.escape(value_display)}</b>\n"
        f"📝 <b>Details:</b> {html.escape(message_text)}\n"
        f"🕒 <b>Time:</b> <code>{html.escape(timestamp)}</code>"
    )


def format_fleet_status(devices: list[dict[str, Any]]) -> str:
    """Format GET /api/devices response into a readable Telegram fleet summary."""
    if not devices:
        return "ℹ️ No vending machines have reported telemetry yet."

    online_count = sum(1 for d in devices if str(d.get("status", "")).upper() == "ONLINE")
    lines = [
        f"🚰 <b>Water Vending Fleet Status</b> ({online_count}/{len(devices)} online)",
        "━━━━━━━━━━━━━━━━━━",
    ]

    for device in devices:
        device_id = html.escape(str(device.get("deviceId", "unknown")))
        location = html.escape(str(device.get("location") or "Unknown location"))
        status = str(device.get("status") or "OFFLINE").upper()
        water_level = device.get("waterLevel")
        tds = device.get("tds")
        temperature = device.get("temperature")
        liters_sold = device.get("litersSold")
        locked = bool(device.get("locked", False))

        status_badge = "🟢 ONLINE" if status == "ONLINE" else "🔴 OFFLINE"
        lock_badge = "🔒 LOCKED" if locked else "🔓 UNLOCKED"

        if isinstance(water_level, (int, float)):
            water_warn = " ⚠️" if water_level < 15.0 else ""
            water_str = f"{water_level:.1f}%{water_warn}"
        else:
            water_str = "N/A"

        if isinstance(tds, (int, float)):
            tds_warn = " 🚨" if tds > 80.0 else ""
            tds_str = f"{tds:.1f} ppm{tds_warn}"
        else:
            tds_str = "N/A"

        temp_str = f"{temperature:.1f}°C" if isinstance(temperature, (int, float)) else "N/A"
        sold_str = f"{liters_sold:.1f} L" if isinstance(liters_sold, (int, float)) else "N/A"
        revenue = device.get("dailyRevenueUzs")
        rev_str = f" | 💰 {int(revenue):,} UZS" if isinstance(revenue, (int, float)) else ""
        fault_str = " | 🔧 FAULT" if device.get("sensorError") else ""

        lines.append(
            f"\n<b>{device_id}</b> ({location})\n"
            f"• Status: {status_badge} | {lock_badge}{fault_str}\n"
            f"• Water: 💧 <b>{water_str}</b> | TDS: 🧪 <b>{tds_str}</b>\n"
            f"• Temp: 🌡 {temp_str} | Sold: 🚰 {sold_str}{rev_str}"
        )

    return "\n".join(lines)


class BackendClient:
    """Async HTTP client for communicating with the Spring Boot backend."""

    def __init__(self, base_url: str, timeout_sec: float = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = aiohttp.ClientTimeout(total=timeout_sec)

    async def get_devices(self) -> list[dict[str, Any]]:
        url = f"{self.base_url}/api/devices"
        async with aiohttp.ClientSession(timeout=self.timeout) as session:
            async with session.get(url) as resp:
                if resp.status >= 400:
                    body = await resp.text()
                    raise RuntimeError(f"Backend returned HTTP {resp.status}: {body}")
                data = await resp.json()
                return data if isinstance(data, list) else []

    async def send_command(self, device_id: str, action: str) -> dict[str, Any]:
        safe_id = quote(device_id, safe="")
        url = f"{self.base_url}/api/devices/{safe_id}/command"
        async with aiohttp.ClientSession(timeout=self.timeout) as session:
            async with session.post(url, json={"action": action}) as resp:
                try:
                    body = await resp.json()
                except Exception:
                    body = {"message": await resp.text()}
                if resp.status >= 400:
                    detail = body.get("message") if isinstance(body, dict) else str(body)
                    raise RuntimeError(f"HTTP {resp.status}: {detail}")
                return body if isinstance(body, dict) else {"status": "PUBLISHED"}


def build_router(backend: BackendClient, admin_chat_id: str | None) -> Router:
    """Create aiogram Router with fleet status and remote control commands."""
    router = Router()

    def _is_authorized(message: Message) -> bool:
        if not admin_chat_id:
            return True
        return str(message.chat.id) == str(admin_chat_id)

    async def _reject_unauthorized(message: Message) -> None:
        logger.warning(
            "Rejected unauthorized command from chat_id=%s (expected=%s)",
            message.chat.id,
            admin_chat_id,
        )
        await message.answer(
            "⛔ Unauthorized chat. Configure <code>TELEGRAM_ADMIN_CHAT_ID</code> "
            f"with your Chat ID (<code>{message.chat.id}</code>) to manage machines."
        )

    @router.message(CommandStart())
    @router.message(Command("help"))
    async def cmd_start(message: Message) -> None:
        chat_id = message.chat.id
        admin_hint = ""
        if not admin_chat_id:
            admin_hint = (
                "\n\n⚙️ <b>Setup Tip:</b> Add this line to your <code>.env</code> file to receive automatic alerts:\n"
                f"<code>TELEGRAM_ADMIN_CHAT_ID={chat_id}</code>"
            )
        await message.answer(
            "🚰 <b>Smart Water Vending Telemetry Bot</b>\n"
            f"Your Chat ID: <code>{chat_id}</code>\n\n"
            "<b>Available Commands:</b>\n"
            "• <code>/status</code> — View all machines' water level, TDS, online & lock state\n"
            "• <code>/lock &lt;device_id&gt;</code> — Lock a vending machine\n"
            "• <code>/unlock &lt;device_id&gt;</code> — Unlock a vending machine\n"
            "• <code>/refill &lt;device_id&gt;</code> — Refill tank to 100%\n"
            "• <code>/reboot &lt;device_id&gt;</code> — Reboot a vending machine"
            f"{admin_hint}"
        )

    @router.message(Command("status"))
    async def cmd_status(message: Message) -> None:
        if not _is_authorized(message):
            await _reject_unauthorized(message)
            return
        try:
            devices = await backend.get_devices()
            await message.answer(format_fleet_status(devices))
        except Exception as exc:
            logger.error("Failed to fetch fleet status from backend: %s", exc)
            await message.answer(f"❌ Could not fetch fleet status from backend:\n<code>{html.escape(str(exc))}</code>")

    async def _execute_device_action(
        message: Message,
        command: CommandObject,
        action: str,
        success_emoji: str,
    ) -> None:
        if not _is_authorized(message):
            await _reject_unauthorized(message)
            return

        args = (command.args or "").strip().split()
        if not args:
            cmd_name = action.lower()
            await message.answer(
                f"ℹ️ Usage: <code>/{cmd_name} &lt;device_id&gt;</code>\n"
                f"Example: <code>/{cmd_name} vending-01</code>"
            )
            return

        device_id = args[0].strip()
        try:
            resp = await backend.send_command(device_id, action)
            cmd_id = str(resp.get("commandId") or "")[:8]
            cmd_suffix = f" (ID: <code>{html.escape(cmd_id)}</code>, status: <b>{html.escape(str(resp.get('status', 'PENDING')))}</b>)" if cmd_id else ""
            await message.answer(
                f"{success_emoji} Dispatched <b>{action}</b> command to <code>{html.escape(device_id)}</code>{cmd_suffix}."
            )
        except Exception as exc:
            logger.error("Failed to send %s to %s: %s", action, device_id, exc)
            await message.answer(
                f"❌ Failed to send <b>{action}</b> to <code>{html.escape(device_id)}</code>:\n"
                f"<code>{html.escape(str(exc))}</code>"
            )

    @router.message(Command("lock"))
    async def cmd_lock(message: Message, command: CommandObject) -> None:
        await _execute_device_action(message, command, "LOCK", "🔒")

    @router.message(Command("unlock"))
    async def cmd_unlock(message: Message, command: CommandObject) -> None:
        await _execute_device_action(message, command, "UNLOCK", "🔓")

    @router.message(Command("refill"))
    async def cmd_refill(message: Message, command: CommandObject) -> None:
        await _execute_device_action(message, command, "REFILL", "💧")

    @router.message(Command("reboot"))
    async def cmd_reboot(message: Message, command: CommandObject) -> None:
        await _execute_device_action(message, command, "REBOOT", "🔄")

    return router


async def mqtt_alert_listener(
    bot: Bot,
    mqtt_host: str,
    mqtt_port: int,
    admin_chat_id: str | None,
    mqtt_username: str | None = None,
    mqtt_password: str | None = None,
) -> None:
    """Subscribe to `vending/+/alert` and push alerts to Telegram with automatic reconnect."""
    topic_filter = "vending/+/alert"
    reconnect_interval = 3

    while True:
        try:
            logger.info(
                "Connecting to MQTT broker at %s:%s (user=%s)...",
                mqtt_host,
                mqtt_port,
                mqtt_username or "anonymous",
            )
            async with aiomqtt.Client(
                hostname=mqtt_host,
                port=mqtt_port,
                username=mqtt_username or None,
                password=mqtt_password if mqtt_username else None,
                identifier="water-vending-telegram-bot",
            ) as client:
                await client.subscribe(topic_filter, qos=1)
                logger.info("Subscribed to MQTT alert topic: %s", topic_filter)

                async for message in client.messages:
                    topic_str = str(message.topic)
                    parts = topic_str.split("/")
                    topic_device_id = parts[1] if len(parts) == 3 else "unknown"

                    raw_body = message.payload.decode("utf-8", errors="replace") if isinstance(
                        message.payload, (bytes, bytearray)
                    ) else str(message.payload)

                    try:
                        payload = json.loads(raw_body)
                        if not isinstance(payload, dict):
                            raise ValueError("Alert payload must be a JSON object")
                    except Exception as exc:
                        logger.warning("Ignoring invalid alert JSON on %s: %s", topic_str, exc)
                        continue

                    logger.info(
                        "Received MQTT alert [%s] for %s",
                        payload.get("type"),
                        payload.get("device_id", topic_device_id),
                    )

                    if not admin_chat_id:
                        logger.warning(
                            "TELEGRAM_ADMIN_CHAT_ID is not set — skipping Telegram notification for %s (%s). "
                            "Send /start to your bot to find your Chat ID.",
                            payload.get("device_id", topic_device_id),
                            payload.get("type"),
                        )
                        continue

                    formatted = format_alert_message(payload, topic_device_id)
                    try:
                        await bot.send_message(chat_id=admin_chat_id, text=formatted)
                    except Exception as exc:
                        logger.error("Failed to send Telegram alert to chat %s: %s", admin_chat_id, exc)

        except asyncio.CancelledError:
            logger.info("MQTT alert listener cancelled — shutting down")
            raise
        except aiomqtt.MqttError as exc:
            logger.warning("MQTT connection error (%s); reconnecting in %ss...", exc, reconnect_interval)
            await asyncio.sleep(reconnect_interval)
        except Exception as exc:
            logger.error("Unexpected MQTT listener error (%s); retrying in %ss...", exc, reconnect_interval)
            await asyncio.sleep(reconnect_interval)


async def run_bot() -> None:
    token = _clean_env("TELEGRAM_BOT_TOKEN")
    if token.lower() in PLACEHOLDER_TOKENS:
        logger.warning(
            "TELEGRAM_BOT_TOKEN is not set (or still uses a placeholder). "
            "Set TELEGRAM_BOT_TOKEN in .env and restart the telegram-bot container to enable Telegram alerts."
        )
        return

    raw_chat_id = _clean_env("TELEGRAM_ADMIN_CHAT_ID")
    admin_chat_id: str | None = None if raw_chat_id.lower() in PLACEHOLDER_CHAT_IDS else raw_chat_id
    if not admin_chat_id:
        logger.warning(
            "TELEGRAM_ADMIN_CHAT_ID is not set yet. Bot commands will run, and you can send /start "
            "to the bot to obtain your Chat ID, then add TELEGRAM_ADMIN_CHAT_ID to .env."
        )

    mqtt_host = _clean_env("MQTT_HOST", "mosquitto")
    mqtt_port = _parse_int_env("MQTT_PORT", 1883)
    mqtt_username = _clean_env("MQTT_USERNAME") or None
    mqtt_password = os.getenv("MQTT_PASSWORD", "")
    backend_url = _clean_env("BACKEND_URL", "http://backend:8080")

    try:
        bot = Bot(
            token=token,
            default=DefaultBotProperties(parse_mode=ParseMode.HTML),
        )
    except TokenValidationError:
        logger.warning(
            "TELEGRAM_BOT_TOKEN has an invalid format. "
            "Check your BotFather token in .env and restart the telegram-bot container."
        )
        return
    dp = Dispatcher()
    backend = BackendClient(backend_url)
    dp.include_router(build_router(backend, admin_chat_id))

    try:
        await bot.set_my_commands([
            BotCommand(command="status", description="Show water level, TDS, status & lock state for all kiosks"),
            BotCommand(command="lock", description="Lock a kiosk: /lock <device_id>"),
            BotCommand(command="unlock", description="Unlock a kiosk: /unlock <device_id>"),
            BotCommand(command="refill", description="Refill a kiosk tank: /refill <device_id>"),
            BotCommand(command="reboot", description="Reboot a kiosk: /reboot <device_id>"),
            BotCommand(command="help", description="Show help and your Chat ID"),
        ])
    except Exception as exc:
        logger.warning("Could not register Telegram slash commands (check TELEGRAM_BOT_TOKEN): %s", exc)

    mqtt_task = asyncio.create_task(
        mqtt_alert_listener(bot, mqtt_host, mqtt_port, admin_chat_id, mqtt_username, mqtt_password),
        name="mqtt-alert-listener",
    )

    logger.info(
        "Starting Telegram bot polling (backend=%s, mqtt=%s:%s, admin_chat_id=%s)",
        backend_url,
        mqtt_host,
        mqtt_port,
        admin_chat_id or "UNSET",
    )

    try:
        await dp.start_polling(bot, handle_signals=True)
    except TelegramUnauthorizedError:
        logger.warning(
            "Telegram rejected TELEGRAM_BOT_TOKEN (401 Unauthorized). "
            "Verify or regenerate your BotFather token in .env and restart telegram-bot."
        )
    finally:
        mqtt_task.cancel()
        try:
            await mqtt_task
        except asyncio.CancelledError:
            pass
        await bot.session.close()
        logger.info("Telegram bot stopped cleanly")


def main() -> None:
    try:
        asyncio.run(run_bot())
    except KeyboardInterrupt:
        sys.exit(0)


if __name__ == "__main__":
    main()
