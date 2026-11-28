import { useEffect, useRef, useState } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client';

const WS_URL = import.meta.env.VITE_WS_URL || '/ws';

export function useTelemetrySocket({ onTelemetry, onStatus, onAlert, onAck, onReconnect }) {
  const [connected, setConnected] = useState(false);

  const handlersRef = useRef({ onTelemetry, onStatus, onAlert, onAck, onReconnect });
  handlersRef.current = { onTelemetry, onStatus, onAlert, onAck, onReconnect };

  useEffect(() => {
    let active = true;
    let hasConnectedOnce = false;

    const client = new Client({
      webSocketFactory: () => new SockJS(WS_URL),
      reconnectDelay: 3000,
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      debug: () => {},
      onConnect: () => {
        if (!active) return;
        setConnected(true);

        if (hasConnectedOnce) {
          handlersRef.current.onReconnect?.();
        }
        hasConnectedOnce = true;

        client.subscribe('/topic/telemetry', (frame) => {
          if (!active) return;
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onTelemetry?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/telemetry message:', err);
          }
        });

        client.subscribe('/topic/status', (frame) => {
          if (!active) return;
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onStatus?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/status message:', err);
          }
        });

        client.subscribe('/topic/alerts', (frame) => {
          if (!active) return;
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onAlert?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/alerts message:', err);
          }
        });

        client.subscribe('/topic/acks', (frame) => {
          if (!active) return;
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onAck?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/acks message:', err);
          }
        });
      },
      onDisconnect: () => {
        if (active) setConnected(false);
      },
      onWebSocketClose: () => {
        if (active) setConnected(false);
      },
      onStompError: (frame) => {
        console.error('STOMP broker error:', frame.headers?.message, frame.body);
        if (active) setConnected(false);
      },
    });

    client.activate();

    return () => {
      active = false;
      client.deactivate();
    };
  }, []);

  return { connected };
}
