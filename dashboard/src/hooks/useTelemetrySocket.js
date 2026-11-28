import { useEffect, useRef, useState } from 'react';
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client';

const WS_URL = import.meta.env.VITE_WS_URL || '/ws';

export function useTelemetrySocket({ onTelemetry, onStatus, onAlert, onAck }) {
  const [connected, setConnected] = useState(false);

  const handlersRef = useRef({ onTelemetry, onStatus, onAlert, onAck });
  handlersRef.current = { onTelemetry, onStatus, onAlert, onAck };

  useEffect(() => {
    const client = new Client({
      webSocketFactory: () => new SockJS(WS_URL),
      reconnectDelay: 3000,
      heartbeatIncoming: 10000,
      heartbeatOutgoing: 10000,
      debug: () => {},
      onConnect: () => {
        setConnected(true);

        client.subscribe('/topic/telemetry', (frame) => {
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onTelemetry?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/telemetry message:', err);
          }
        });

        client.subscribe('/topic/status', (frame) => {
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onStatus?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/status message:', err);
          }
        });

        client.subscribe('/topic/alerts', (frame) => {
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onAlert?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/alerts message:', err);
          }
        });

        client.subscribe('/topic/acks', (frame) => {
          try {
            const payload = JSON.parse(frame.body);
            handlersRef.current.onAck?.(payload);
          } catch (err) {
            console.error('Failed to parse /topic/acks message:', err);
          }
        });
      },
      onDisconnect: () => {
        setConnected(false);
      },
      onWebSocketClose: () => {
        setConnected(false);
      },
      onStompError: (frame) => {
        console.error('STOMP broker error:', frame.headers?.message, frame.body);
        setConnected(false);
      },
    });

    client.activate();

    return () => {
      client.deactivate();
    };
  }, []);

  return { connected };
}
