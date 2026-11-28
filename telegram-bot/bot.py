"""Smart Water Vending Telemetry System — Telegram Alert & Monitoring Bot (O'zbek tilida).

Async service built with aiogram v3 and aiomqtt:
- Subscribes to MQTT `vending/+/alert` and forwards real-time Uzbek emoji alerts to TELEGRAM_ADMIN_CHAT_ID.
- Exposes admin commands: /status, /lock <device_id>, /unlock <device_id>, /refill <device_id>, /reboot <device_id>.
"""

from __future__ import annotations

import asyncio
import html
import json
import logging
import os
import re
import sys
from datetime import datetime, timedelta, timezone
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

TASHKENT_TZ = timezone(timedelta(hours=5))
DEVICE_ID_RE = re.compile(r"^[a-z0-9-]+$")
TELEGRAM_MAX_LEN = 3950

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
    "LOW_WATER": ("💧⚠️", "Suv darajasi kamayib qoldi!", "%"),
    "DEVICE_OFFLINE": ("🔴🔌", "Apparat aloqadan uzildi!", ""),
    "HIGH_TDS": ("🧪🚨", "Suv sifati buzildi (TDS yuqori)!", " ppm"),
    "SENSOR_FAULT": ("🔧🚨", "Datchik nosozligi aniqlandi!", "°C"),
}

ACTION_LABELS_UZ: dict[str, str] = {
    "LOCK": "QULFLASH (LOCK)",
    "UNLOCK": "QULFNI OCHISH (UNLOCK)",
    "REFILL": "BAKNI TO'LDIRISH (REFILL)",
    "REBOOT": "QAYTA YUKLASH (REBOOT)",
}

STATUS_LABELS_UZ: dict[str, str] = {
    "PENDING": "KUTILMOQDA",
    "EXECUTED": "BAJARILDI",
    "FAILED": "XATOLIK",
    "PUBLISHED": "YUBORILDI",
}


def _clean_env(name: str, default: str = "") -> str:
    return os.getenv(name, default).strip()


def _parse_int_env(name: str, default: int) -> int:
    raw = _clean_env(name)
    try:
        return int(raw) if raw else default
    except ValueError:
        return default


def _is_number(val: Any) -> bool:
    return isinstance(val, (int, float)) and not isinstance(val, bool)


def _truncate_text(text: str, max_len: int = TELEGRAM_MAX_LEN) -> str:
    if len(text) <= max_len:
        return text
    return text[: max_len - 20] + "\n... (qisqartirildi)"


def format_tashkent_time(raw_timestamp: str) -> str:
    """Convert ISO-8601 UTC timestamp to readable Tashkent time (UTC+5)."""
    if not raw_timestamp or raw_timestamp == "N/A":
        return "Noma'lum"
    try:
        normalized = raw_timestamp.replace("Z", "+00:00")
        dt = datetime.fromisoformat(normalized)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        local_dt = dt.astimezone(TASHKENT_TZ)
        return local_dt.strftime("%d.%m.%Y %H:%M:%S (Toshkent)")
    except ValueError:
        return raw_timestamp


def _build_uzbek_alert_details(
    alert_type: str,
    device_id: str,
    raw_value: Any,
    fallback_message: str,
) -> str:
    if alert_type == "LOW_WATER":
        val_txt = f"{raw_value:.1f}%" if _is_number(raw_value) else "15% dan past"
        return f"Suv baki {val_txt} ga tushdi (15% chegaradan past). Bakni to'ldirish kerak."
    if alert_type == "DEVICE_OFFLINE":
        return f"{device_id} apparati OFFLAYN holatiga o'tdi (svet yoki internet uzilgan bo'lishi mumkin)."
    if alert_type == "HIGH_TDS":
        val_txt = f"{raw_value:.1f} ppm" if _is_number(raw_value) else "80 ppm dan yuqori"
        return (
            f"Suvdagi tuz va aralashmalar miqdori {val_txt} ga ko'tarildi "
            "(me'yor: 80 ppm gacha). Filtrni tekshiring yoki apparatni qulflang!"
        )
    if alert_type == "SENSOR_FAULT":
        if _is_number(raw_value) and (raw_value < -10.0 or raw_value > 60.0):
            return f"Harorat datchigi noto'g'ri qiymat bermoqda ({raw_value:.1f}°C). Texnik tekshiruv kerak."
        return "Apparat datchigida nosozlik signali (sensor_error) qayd etildi. Texnik tekshiruv kerak."
    return fallback_message or "Ogohlantirish holati aniqlandi."


def format_alert_message(payload: dict[str, Any], topic_device_id: str) -> str:
    """Format an incoming MQTT alert JSON payload as an emoji-rich Uzbek HTML message."""
    device_id = str(payload.get("device_id") or topic_device_id)
    alert_type = str(payload.get("type") or "UNKNOWN").upper()
    fallback_msg = str(payload.get("message") or "")
    raw_value = payload.get("value")
    raw_ts = str(payload.get("timestamp") or "N/A")

    emoji, title, unit = ALERT_META.get(alert_type, ("⚠️", "Tizim ogohlantirishi", ""))

    if alert_type == "DEVICE_OFFLINE":
        value_display = "OFFLAYN"
    elif _is_number(raw_value):
        value_display = f"{raw_value:.1f}{unit}"
    elif raw_value is not None:
        value_display = f"{raw_value}{unit}"
    else:
        value_display = "Noma'lum"

    details_uz = _build_uzbek_alert_details(alert_type, device_id, raw_value, fallback_msg)
    time_display = format_tashkent_time(raw_ts)

    return _truncate_text(
        f"{emoji} <b>{html.escape(title)}</b>\n"
        f"━━━━━━━━━━━━━━━━━━\n"
        f"🖥 <b>Apparat:</b> <code>{html.escape(device_id)}</code>\n"
        f"🏷 <b>Turi:</b> <code>{html.escape(alert_type)}</code>\n"
        f"📊 <b>Ko'rsatkich:</b> <b>{html.escape(value_display)}</b>\n"
        f"📝 <b>Tafsilot:</b> {html.escape(details_uz)}\n"
        f"🕒 <b>Vaqt:</b> <code>{html.escape(time_display)}</code>"
    )


def format_fleet_status(devices: list[dict[str, Any]]) -> str:
    """Format GET /api/devices response into a readable Uzbek Telegram fleet summary."""
    if not devices:
        return "ℹ️ Hozircha hech qaysi suv apparatidan ma'lumot kelmagan."

    online_count = sum(1 for d in devices if str(d.get("status") or "").upper() == "ONLINE")
    total_revenue = sum(int(d.get("dailyRevenueUzs") or 0) for d in devices if _is_number(d.get("dailyRevenueUzs")))
    lines = [
        f"🚰 <b>Suv apparatlari holati</b> ({online_count}/{len(devices)} onlayn)",
        f"💰 <b>Jami tushum:</b> <b>{total_revenue:,} so'm</b>",
        "━━━━━━━━━━━━━━━━━━",
    ]

    for device in devices:
        device_id = html.escape(str(device.get("deviceId") or "noma'lum"))
        location = html.escape(str(device.get("location") or "Toshkent"))
        status = str(device.get("status") or "OFFLINE").upper()
        water_level = device.get("waterLevel")
        tds = device.get("tds")
        temperature = device.get("temperature")
        liters_sold = device.get("litersSold")
        locked = bool(device.get("locked", False))

        status_badge = "🟢 ONLAYN" if status == "ONLINE" else "🔴 OFFLAYN"
        lock_badge = "🔒 QULFLANGAN" if locked else "🔓 OCHIQ"

        if _is_number(water_level):
            water_warn = " ⚠️" if water_level < 15.0 else ""
            water_str = f"{water_level:.1f}%{water_warn}"
        else:
            water_str = "Yo'q"

        if _is_number(tds):
            tds_warn = " 🚨" if tds > 80.0 else ""
            tds_str = f"{tds:.1f} ppm{tds_warn}"
        else:
            tds_str = "Yo'q"

        temp_str = f"{temperature:.1f}°C" if _is_number(temperature) else "Yo'q"
        sold_str = f"{liters_sold:.1f} L" if _is_number(liters_sold) else "Yo'q"
        revenue = device.get("dailyRevenueUzs")
        rev_str = f" | 💰 {int(revenue):,} so'm" if _is_number(revenue) else ""
        fault_str = " | 🔧 DATCHIK NOSOZ" if device.get("sensorError") else ""

        lines.append(
            f"\n<b>{device_id}</b> ({location})\n"
            f"• Holat: {status_badge} | {lock_badge}{fault_str}\n"
            f"• Suv: 💧 <b>{water_str}</b> | Sifat (TDS): 🧪 <b>{tds_str}</b>\n"
            f"• Harorat: 🌡 {temp_str} | Sotildi: 🚰 {sold_str}{rev_str}"
        )

    return _truncate_text("\n".join(lines))


class BackendClient:
    """Async HTTP client reusing a single aiohttp.ClientSession for backend calls."""

    def __init__(self, base_url: str, timeout_sec: float = 10.0) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = aiohttp.ClientTimeout(total=timeout_sec)
        self._session: aiohttp.ClientSession | None = None

    async def _get_session(self) -> aiohttp.ClientSession:
        if self._session is None or self._session.closed:
            self._session = aiohttp.ClientSession(timeout=self.timeout)
        return self._session

    async def close(self) -> None:
        if self._session is not None and not self._session.closed:
            await self._session.close()
            self._session = None

    async def get_devices(self) -> list[dict[str, Any]]:
        url = f"{self.base_url}/api/devices"
        session = await self._get_session()
        async with session.get(url) as resp:
            if resp.status >= 400:
                body = (await resp.text())[:300]
                raise RuntimeError(f"Server xatoligi (HTTP {resp.status}): {body}")
            data = await resp.json()
            return data if isinstance(data, list) else []

    async def send_command(self, device_id: str, action: str) -> dict[str, Any]:
        safe_id = quote(device_id, safe="")
        url = f"{self.base_url}/api/devices/{safe_id}/command"
        session = await self._get_session()
        async with session.post(url, json={"action": action}) as resp:
            try:
                body = await resp.json()
            except Exception:
                body = {"message": (await resp.text())[:300]}
            if resp.status >= 400:
                detail = body.get("message") if isinstance(body, dict) else str(body)
                raise RuntimeError(f"HTTP {resp.status}: {str(detail)[:300]}")
            return body if isinstance(body, dict) else {"status": "PUBLISHED"}


def build_router(backend: BackendClient, admin_chat_id: str | None) -> Router:
    """Create aiogram Router with Uzbek fleet status and remote control commands."""
    router = Router()

    def _is_authorized(message: Message) -> bool:
        # Fail-closed when TELEGRAM_ADMIN_CHAT_ID is unset
        if not admin_chat_id:
            return False
        return str(message.chat.id) == str(admin_chat_id)

    async def _reject_unauthorized(message: Message) -> None:
        logger.warning(
            "Rejected unauthorized command from chat_id=%s (expected=%s)",
            message.chat.id,
            admin_chat_id or "UNSET",
        )
        await message.answer(
            "⛔ Ruxsat etilmagan foydalanuvchi.\n"
            f"Boshqarish uchun <code>.env</code> faylida <code>TELEGRAM_ADMIN_CHAT_ID={message.chat.id}</code> qilib sozlang va botni qayta ishga tushiring."
        )

    @router.message(CommandStart())
    @router.message(Command("help"))
    async def cmd_start(message: Message) -> None:
        chat_id = message.chat.id
        admin_hint = ""
        if not admin_chat_id:
            admin_hint = (
                "\n\n⚙️ <b>Sozlash:</b> Boshqaruv va ogohlantirishlarni yoqish uchun <code>.env</code> fayliga quyidagini qo'shing:\n"
                f"<code>TELEGRAM_ADMIN_CHAT_ID={chat_id}</code>"
            )
        await message.answer(
            "🚰 <b>Aqlli Suv Apparatlari Nazorat Boti</b>\n"
            f"Sizning Chat ID: <code>{chat_id}</code>\n\n"
            "<b>Mavjud buyruqlar:</b>\n"
            "• <code>/status</code> — Barcha apparatlar holati (suv, TDS, tushum, qulf)\n"
            "• <code>/lock &lt;apparat_id&gt;</code> — Apparatni qulflash (masalan: <code>/lock vending-01</code>)\n"
            "• <code>/unlock &lt;apparat_id&gt;</code> — Apparat qulfini ochish\n"
            "• <code>/refill &lt;apparat_id&gt;</code> — Suv bakini 100% ga to'ldirish\n"
            "• <code>/reboot &lt;apparat_id&gt;</code> — Apparatni masofadan qayta yuklash"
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
            await message.answer(
                f"❌ Serverdan apparatlar holatini olib bo'lmadi:\n<code>{html.escape(str(exc)[:300])}</code>"
            )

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
                f"ℹ️ Foydalanish: <code>/{cmd_name} &lt;apparat_id&gt;</code>\n"
                f"Misol: <code>/{cmd_name} vending-01</code>"
            )
            return

        device_id = args[0].strip().lower()
        if not DEVICE_ID_RE.match(device_id):
            await message.answer(
                f"❌ Noto'g'ri apparat ID: <code>{html.escape(device_id)}</code>\n"
                "Faqat kichik harflar, raqamlar va chiziqcha ishlating (masalan: <code>vending-01</code>)."
            )
            return

        action_uz = ACTION_LABELS_UZ.get(action, action)
        try:
            resp = await backend.send_command(device_id, action)
            cmd_id = str(resp.get("commandId") or "")[:8]
            raw_status = str(resp.get("status") or "PENDING").upper()
            status_uz = STATUS_LABELS_UZ.get(raw_status, raw_status)
            cmd_suffix = (
                f"\n🆔 Buyruq ID: <code>{html.escape(cmd_id)}</code> • Holat: <b>{html.escape(status_uz)}</b>"
                if cmd_id
                else ""
            )
            await message.answer(
                f"{success_emoji} <code>{html.escape(device_id)}</code> apparatiga "
                f"<b>{html.escape(action_uz)}</b> buyrug'i yuborildi.{cmd_suffix}"
            )
        except Exception as exc:
            logger.error("Failed to send %s to %s: %s", action, device_id, exc)
            await message.answer(
                f"❌ <code>{html.escape(device_id)}</code> apparatiga <b>{html.escape(action_uz)}</b> "
                f"buyrug'ini yuborishda xatolik:\n<code>{html.escape(str(exc)[:300])}</code>"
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
    """Subscribe to `vending/+/alert` and push alerts to Telegram with exponential reconnect backoff."""
    topic_filter = "vending/+/alert"
    backoff_sec = 3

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
                backoff_sec = 3

                async for message in client.messages:
                    topic_str = str(message.topic)
                    parts = topic_str.split("/")
                    topic_device_id = parts[1] if len(parts) == 3 else "noma'lum"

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
            logger.warning("MQTT connection error (%s); reconnecting in %ss...", exc, backoff_sec)
            await asyncio.sleep(backoff_sec)
            backoff_sec = min(30, backoff_sec * 2)
        except Exception as exc:
            logger.error("Unexpected MQTT listener error (%s); retrying in %ss...", exc, backoff_sec)
            await asyncio.sleep(backoff_sec)
            backoff_sec = min(30, backoff_sec * 2)


async def run_bot() -> None:
    token = _clean_env("TELEGRAM_BOT_TOKEN")
    if token.lower() in PLACEHOLDER_TOKENS:
        logger.warning(
            "TELEGRAM_BOT_TOKEN is not set (or still uses a placeholder). "
            "Set TELEGRAM_BOT_TOKEN in .env and restart the telegram-bot container to enable Telegram alerts."
        )
        return

    raw_chat_id = _clean_env("TELEGRAM_ADMIN_CHAT_ID")
    admin_chat_id: str | None = None
    if raw_chat_id.lower() not in PLACEHOLDER_CHAT_IDS:
        try:
            int(raw_chat_id)
            admin_chat_id = raw_chat_id
        except ValueError:
            logger.warning(
                "TELEGRAM_ADMIN_CHAT_ID='%s' is not a valid numeric Telegram chat ID — treating as unset.",
                raw_chat_id,
            )

    if not admin_chat_id:
        logger.warning(
            "TELEGRAM_ADMIN_CHAT_ID is not set yet. Send /start to the bot to obtain your Chat ID, "
            "then add TELEGRAM_ADMIN_CHAT_ID to .env and restart telegram-bot."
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
            BotCommand(command="start", description="Botni boshlash va Chat ID ni ko'rish"),
            BotCommand(command="status", description="Barcha apparatlar holatini ko'rish (suv, TDS, tushum)"),
            BotCommand(command="lock", description="Apparatni qulflash: /lock <apparat_id>"),
            BotCommand(command="unlock", description="Apparat qulfini ochish: /unlock <apparat_id>"),
            BotCommand(command="refill", description="Suv bakini 100% to'ldirish: /refill <apparat_id>"),
            BotCommand(command="reboot", description="Apparatni qayta yuklash: /reboot <apparat_id>"),
            BotCommand(command="help", description="Yordam va buyruqlar ro'yxati"),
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
        await backend.close()
        await bot.session.close()
        logger.info("Telegram bot stopped cleanly")


def main() -> None:
    try:
        asyncio.run(run_bot())
    except KeyboardInterrupt:
        sys.exit(0)


if __name__ == "__main__":
    main()
