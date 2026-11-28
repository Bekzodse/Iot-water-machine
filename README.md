# Smart Water Vending Telemetry System

Hardware-less IoT university course project built as a monorepo with simulated smart water vending kiosks, MQTT messaging, a Spring Boot backend, a Telegram alert bot, and a real-time React dashboard.

## Monorepo Structure

```text
.
├── mosquitto/           # Eclipse Mosquitto MQTT broker configuration
│   └── config/
│       └── mosquitto.conf
├── simulator/           # Virtual IoT devices (Python + paho-mqtt)
├── backend/             # REST, MQTT & WebSocket/STOMP server (Java 21 + Spring Boot)
├── telegram-bot/        # Real-time alert bot (Python + aiogram v3)
├── dashboard/           # Live monitoring & control UI (React + Vite + Tailwind + Recharts)
├── docker-compose.yml   # Local Docker Compose stack
├── .env.example         # Environment variable template
└── MQTT_CONTRACT.md     # Canonical MQTT topics, QoS, LWT, and JSON schemas
```

## Quick Start (Step 1 — Infrastructure)

1. Copy `.env.example` to `.env`:
   ```bash
   cp .env.example .env
   ```
2. Start Mosquitto and PostgreSQL:
   ```bash
   docker compose up -d
   ```
3. Check service health:
   ```bash
   docker compose ps
   ```

See [`MQTT_CONTRACT.md`](./MQTT_CONTRACT.md) for the complete MQTT topic specification and manual smoke-test commands.
