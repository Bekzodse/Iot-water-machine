import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Droplets, Moon, Sun, RefreshCw, Radio } from 'lucide-react';
import {
  fetchAlerts,
  fetchDeviceCommands,
  fetchDevices,
  fetchDeviceTelemetry,
  sendDeviceCommand,
} from './services/api';
import { useTelemetrySocket } from './hooks/useTelemetrySocket';
import KpiBar from './components/KpiBar';
import FleetMap from './components/FleetMap';
import MachineCard from './components/MachineCard';
import FaultInjectionDrawer from './components/FaultInjectionDrawer';
import AnalyticsPanel from './components/AnalyticsPanel';
import AlertFeed from './components/AlertFeed';
import ToastContainer from './components/ToastContainer';

const MAX_HISTORY_POINTS = 30;
const MAX_ALERTS = 30;
const MAX_COMMANDS = 10;

function sortDevices(list) {
  return [...list].sort((a, b) => (a.deviceId || '').localeCompare(b.deviceId || ''));
}

export default function App() {
  const [isDark, setIsDark] = useState(() => {
    const saved = localStorage.getItem('theme');
    return saved ? saved === 'dark' : true;
  });

  const [devices, setDevices] = useState([]);
  const [selectedDeviceId, setSelectedDeviceId] = useState(null);
  const [telemetryByDevice, setTelemetryByDevice] = useState({});
  const [commandsByDevice, setCommandsByDevice] = useState({});
  const [historyLoading, setHistoryLoading] = useState(false);
  const [alerts, setAlerts] = useState([]);
  const [pendingCommands, setPendingCommands] = useState({});
  const [recentAcks, setRecentAcks] = useState({});
  const [loadingInitial, setLoadingInitial] = useState(true);
  const [toasts, setToasts] = useState([]);

  const toastSeqRef = useRef(0);
  const bufferedToastBatchRef = useRef({});
  const ackedCommandIdsRef = useRef(new Set());

  // Sync dark/light class on <html>
  useEffect(() => {
    const root = document.documentElement;
    if (isDark) {
      root.classList.add('dark');
    } else {
      root.classList.remove('dark');
    }
    localStorage.setItem('theme', isDark ? 'dark' : 'light');
  }, [isDark]);

  const addToast = useCallback((title, message, variant = 'success') => {
    const id = ++toastSeqRef.current;
    setToasts((prev) => [...prev.slice(-3), { id, title, message, variant }]);
    setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id));
    }, 4500);
  }, []);

  const dismissToast = useCallback((id) => {
    setToasts((prev) => prev.filter((t) => t.id !== id));
  }, []);

  const loadInitialState = useCallback(async () => {
    try {
      const [deviceList, alertList] = await Promise.all([
        fetchDevices(),
        fetchAlerts(20),
      ]);
      const sorted = sortDevices(deviceList || []);
      setDevices(sorted);
      setAlerts(alertList || []);
      setSelectedDeviceId((prev) => {
        if (prev && sorted.some((d) => d.deviceId === prev)) return prev;
        return sorted.length > 0 ? sorted[0].deviceId : null;
      });
    } catch (err) {
      addToast('Backend Unreachable', err.message, 'error');
    } finally {
      setLoadingInitial(false);
    }
  }, [addToast]);

  useEffect(() => {
    loadInitialState();
  }, [loadInitialState]);

  // Fetch recent telemetry & command ACK history whenever the selected machine changes
  useEffect(() => {
    if (!selectedDeviceId) return;
    let cancelled = false;
    setHistoryLoading(true);

    Promise.all([
      fetchDeviceTelemetry(selectedDeviceId, MAX_HISTORY_POINTS),
      fetchDeviceCommands(selectedDeviceId, MAX_COMMANDS),
    ])
      .then(([records, cmdLogs]) => {
        if (cancelled) return;
        setTelemetryByDevice((prev) => ({
          ...prev,
          [selectedDeviceId]: records || [],
        }));
        setCommandsByDevice((prev) => ({
          ...prev,
          [selectedDeviceId]: cmdLogs || [],
        }));
      })
      .catch((err) => {
        if (!cancelled) {
          addToast('History Load Failed', err.message, 'error');
        }
      })
      .finally(() => {
        if (!cancelled) setHistoryLoading(false);
      });

    return () => {
      cancelled = true;
    };
  }, [selectedDeviceId, addToast]);

  // Debounced toast when offline Store-and-Forward buffered telemetry is recovered
  const notifyBufferedRecovery = useCallback(
    (deviceId) => {
      const batches = bufferedToastBatchRef.current;
      if (!batches[deviceId]) {
        batches[deviceId] = { count: 0, timer: null };
      }
      batches[deviceId].count += 1;
      if (batches[deviceId].timer) {
        clearTimeout(batches[deviceId].timer);
      }
      batches[deviceId].timer = setTimeout(() => {
        const count = batches[deviceId]?.count || 1;
        delete batches[deviceId];
        addToast(
          'Recovered from Offline Buffer',
          `${deviceId}: replayed ${count} buffered record${count > 1 ? 's' : ''} in chronological order.`,
          'success'
        );
      }, 900);
    },
    [addToast]
  );

  // Real-time WebSocket handlers
  const handleTelemetryMessage = useCallback(
    (deviceUpdate) => {
      if (!deviceUpdate?.deviceId) return;

      setDevices((prev) => {
        const idx = prev.findIndex((d) => d.deviceId === deviceUpdate.deviceId);
        if (idx === -1) {
          return sortDevices([...prev, deviceUpdate]);
        }
        const next = [...prev];
        next[idx] = { ...next[idx], ...deviceUpdate };
        return next;
      });

      setSelectedDeviceId((prev) => prev || deviceUpdate.deviceId);

      // Append point to rolling 30-point chart history in strict chronological order
      setTelemetryByDevice((prev) => {
        const existing = prev[deviceUpdate.deviceId] || [];
        const point = {
          deviceId: deviceUpdate.deviceId,
          waterLevel: deviceUpdate.waterLevel,
          tds: deviceUpdate.tds,
          temperature: deviceUpdate.temperature,
          litersSold: deviceUpdate.litersSold,
          buffered: Boolean(deviceUpdate.buffered),
          sensorError: Boolean(deviceUpdate.sensorError),
          timestamp: deviceUpdate.lastSeen || new Date().toISOString(),
        };
        const merged = [...existing, point].sort(
          (a, b) => new Date(a.timestamp).getTime() - new Date(b.timestamp).getTime()
        );
        return {
          ...prev,
          [deviceUpdate.deviceId]: merged.slice(-MAX_HISTORY_POINTS),
        };
      });

      if (deviceUpdate.buffered) {
        notifyBufferedRecovery(deviceUpdate.deviceId);
      }

      // Mirror backend alert resolution in UI when thresholds recover
      const normalTemp =
        typeof deviceUpdate.temperature === 'number' &&
        deviceUpdate.temperature >= -10 &&
        deviceUpdate.temperature <= 60;
      const sensorHealthy = !deviceUpdate.sensorError && normalTemp;

      if (
        (typeof deviceUpdate.waterLevel === 'number' && deviceUpdate.waterLevel > 20) ||
        (typeof deviceUpdate.tds === 'number' && deviceUpdate.tds <= 75) ||
        sensorHealthy
      ) {
        setAlerts((prev) =>
          prev.map((a) => {
            if (a.deviceId !== deviceUpdate.deviceId || a.resolved) return a;
            if (a.type === 'LOW_WATER' && deviceUpdate.waterLevel > 20) {
              return { ...a, resolved: true };
            }
            if (a.type === 'HIGH_TDS' && deviceUpdate.tds <= 75) {
              return { ...a, resolved: true };
            }
            if (a.type === 'SENSOR_FAULT' && sensorHealthy) {
              return { ...a, resolved: true };
            }
            return a;
          })
        );
      }
    },
    [notifyBufferedRecovery]
  );

  const handleStatusMessage = useCallback((statusUpdate) => {
    if (!statusUpdate?.deviceId) return;

    setDevices((prev) => {
      const idx = prev.findIndex((d) => d.deviceId === statusUpdate.deviceId);
      if (idx === -1) {
        return sortDevices([
          ...prev,
          {
            deviceId: statusUpdate.deviceId,
            location: 'Tashkent',
            status: statusUpdate.status,
            lastSeen: statusUpdate.lastSeen,
            locked: false,
          },
        ]);
      }
      const next = [...prev];
      next[idx] = {
        ...next[idx],
        status: statusUpdate.status,
        lastSeen: statusUpdate.lastSeen || next[idx].lastSeen,
      };
      return next;
    });

    if ((statusUpdate.status || '').toUpperCase() === 'ONLINE') {
      setAlerts((prev) =>
        prev.map((a) =>
          a.deviceId === statusUpdate.deviceId && a.type === 'DEVICE_OFFLINE' && !a.resolved
            ? { ...a, resolved: true }
            : a
        )
      );
    }
  }, []);

  const handleAlertMessage = useCallback(
    (alertMsg) => {
      if (!alertMsg) return;
      setAlerts((prev) => {
        const filtered = alertMsg.id != null ? prev.filter((a) => a.id !== alertMsg.id) : prev;
        return [alertMsg, ...filtered].slice(0, MAX_ALERTS);
      });
      addToast(`${alertMsg.type} — ${alertMsg.deviceId}`, alertMsg.message, 'warning');
    },
    [addToast]
  );

  const handleAckMessage = useCallback(
    (ackMsg) => {
      if (!ackMsg?.deviceId) return;
      const { deviceId, commandId, action, status, message } = ackMsg;

      if (commandId) {
        ackedCommandIdsRef.current.add(commandId);
      }

      // Clear matching Pending ACK spinner on the device
      setPendingCommands((prev) => {
        const current = prev[deviceId];
        if (!current) return prev;
        if (current.commandId === commandId || current.action === action) {
          const next = { ...prev };
          delete next[deviceId];
          return next;
        }
        return prev;
      });

      // Briefly show "Executed" / "Failed" badge on the card
      setRecentAcks((prev) => ({
        ...prev,
        [deviceId]: { commandId, action, status },
      }));
      setTimeout(() => {
        setRecentAcks((prev) => {
          if (prev[deviceId]?.commandId !== commandId) return prev;
          const next = { ...prev };
          delete next[deviceId];
          return next;
        });
      }, 4000);

      // Update compact command history for this machine
      setCommandsByDevice((prev) => {
        const list = prev[deviceId] || [];
        const filtered = list.filter((c) => c.commandId !== commandId);
        return {
          ...prev,
          [deviceId]: [ackMsg, ...filtered].slice(0, MAX_COMMANDS),
        };
      });

      const isExecuted = (status || '').toUpperCase() === 'EXECUTED';
      addToast(
        `ACK ${isExecuted ? 'Executed' : 'Failed'} — ${deviceId}`,
        `${action}: ${message || status}`,
        isExecuted ? 'success' : 'error'
      );
    },
    [addToast]
  );

  const { connected } = useTelemetrySocket({
    onTelemetry: handleTelemetryMessage,
    onStatus: handleStatusMessage,
    onAlert: handleAlertMessage,
    onAck: handleAckMessage,
  });

  const handleSendCommand = useCallback(
    async (deviceId, action) => {
      setPendingCommands((prev) => ({
        ...prev,
        [deviceId]: { commandId: null, action },
      }));

      try {
        const resp = await sendDeviceCommand(deviceId, action);
        const cmdId = resp.commandId;

        // Guard against fast ACKs arriving over WebSocket before HTTP POST resolves
        if (cmdId && ackedCommandIdsRef.current.has(cmdId)) {
          setPendingCommands((prev) => {
            if (prev[deviceId]?.action !== action) return prev;
            const next = { ...prev };
            delete next[deviceId];
            return next;
          });
          return;
        }

        setPendingCommands((prev) => ({
          ...prev,
          [deviceId]: { commandId: cmdId, action },
        }));

        // Immediately record PENDING command in device command history
        setCommandsByDevice((prev) => {
          const list = prev[deviceId] || [];
          if (list.some((c) => c.commandId === cmdId && c.status !== 'PENDING')) {
            return prev;
          }
          const pendingEntry = {
            commandId: cmdId,
            deviceId,
            action,
            status: 'PENDING',
            message: 'Waiting for device ACK...',
            createdAt: resp.timestamp || new Date().toISOString(),
            executedAt: null,
          };
          return {
            ...prev,
            [deviceId]: [pendingEntry, ...list.filter((c) => c.commandId !== cmdId)].slice(
              0,
              MAX_COMMANDS
            ),
          };
        });

        // Fallback timeout if device drops before returning ACK
        setTimeout(() => {
          setPendingCommands((prev) => {
            if (prev[deviceId]?.commandId !== cmdId) return prev;
            const next = { ...prev };
            delete next[deviceId];
            return next;
          });
        }, 25000);
      } catch (err) {
        setPendingCommands((prev) => {
          const next = { ...prev };
          delete next[deviceId];
          return next;
        });
        addToast(`Command Failed (${action})`, `${deviceId}: ${err.message}`, 'error');
      }
    },
    [addToast]
  );

  const selectedDevice = useMemo(
    () => devices.find((d) => d.deviceId === selectedDeviceId) || null,
    [devices, selectedDeviceId]
  );

  const activeAlertCount = useMemo(
    () => alerts.filter((a) => !a.resolved).length,
    [alerts]
  );

  return (
    <div className="min-h-screen bg-slate-50 dark:bg-slate-950 text-slate-900 dark:text-slate-100 transition-colors">
      {/* Top Navbar */}
      <header className="sticky top-0 z-30 border-b border-slate-200/80 dark:border-slate-800/80 bg-white/85 dark:bg-slate-950/85 backdrop-blur-md">
        <div className="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8 h-16 flex items-center justify-between gap-4">
          <div className="flex items-center gap-3 min-w-0">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-gradient-to-br from-sky-500 to-cyan-600 text-white shadow-md shadow-sky-500/20 shrink-0">
              <Droplets className="h-5 w-5" />
            </div>
            <div className="min-w-0">
              <h1 className="text-base sm:text-lg font-bold tracking-tight truncate">
                Smart Water Vending Telemetry
              </h1>
              <p className="text-xs text-slate-500 dark:text-slate-400 truncate">
                Real-time MQTT Fleet Monitor, Map &amp; Closed-Loop Control
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2.5 shrink-0">
            <div
              className={`hidden sm:inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-xs font-semibold ring-1 ${
                connected
                  ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-400 ring-emerald-500/30'
                  : 'bg-amber-500/10 text-amber-700 dark:text-amber-400 ring-amber-500/30'
              }`}
            >
              <Radio className={`h-3.5 w-3.5 ${connected ? 'animate-pulse' : ''}`} />
              {connected ? 'Live Stream' : 'Reconnecting...'}
            </div>

            <button
              type="button"
              onClick={loadInitialState}
              className="inline-flex items-center justify-center rounded-xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 p-2 text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
              title="Refresh from REST API"
              aria-label="Refresh fleet data"
            >
              <RefreshCw className="h-4 w-4" />
            </button>

            <button
              type="button"
              onClick={() => setIsDark((d) => !d)}
              className="inline-flex items-center justify-center rounded-xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900 p-2 text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800 transition-colors"
              title={isDark ? 'Switch to light mode' : 'Switch to dark mode'}
              aria-label="Toggle color theme"
            >
              {isDark ? <Sun className="h-4 w-4 text-amber-400" /> : <Moon className="h-4 w-4 text-slate-700" />}
            </button>
          </div>
        </div>
      </header>

      {/* Main Content */}
      <main className="mx-auto max-w-7xl px-4 sm:px-6 lg:px-8 py-6 space-y-6">
        <KpiBar devices={devices} activeAlertCount={activeAlertCount} />

        {/* Live Interactive Tashkent Map */}
        <FleetMap
          devices={devices}
          selectedDeviceId={selectedDeviceId}
          onSelect={setSelectedDeviceId}
        />

        <div className="grid grid-cols-1 xl:grid-cols-12 gap-6 items-start">
          {/* Left 8 cols: Fleet Grid + Fault Injection Drawer + Analytics & Command History */}
          <div className="xl:col-span-8 space-y-6">
            <section>
              <div className="mb-3 flex items-center justify-between">
                <h2 className="text-sm font-bold uppercase tracking-wider text-slate-500 dark:text-slate-400">
                  Vending Machine Fleet
                </h2>
                <span className="text-xs text-slate-500 dark:text-slate-400">
                  Click any kiosk card to view live charts &amp; fault controls
                </span>
              </div>

              {loadingInitial ? (
                <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
                  {[1, 2, 3].map((n) => (
                    <div
                      key={n}
                      className="h-72 animate-pulse rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/60"
                    />
                  ))}
                </div>
              ) : devices.length === 0 ? (
                <div className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 p-10 text-center">
                  <Droplets className="mx-auto h-9 w-9 text-slate-400" />
                  <p className="mt-2 text-sm font-medium text-slate-700 dark:text-slate-300">
                    Waiting for vending machines to report telemetry...
                  </p>
                  <p className="mt-1 text-xs text-slate-500 dark:text-slate-400">
                    Start the simulator containers and devices will appear automatically in real time.
                  </p>
                </div>
              ) : (
                <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
                  {devices.map((device) => (
                    <MachineCard
                      key={device.deviceId}
                      device={device}
                      selected={device.deviceId === selectedDeviceId}
                      pendingCommand={pendingCommands[device.deviceId]}
                      recentAck={recentAcks[device.deviceId]}
                      onSelect={setSelectedDeviceId}
                      onCommand={handleSendCommand}
                    />
                  ))}
                </div>
              )}
            </section>

            {/* Collapsible Demo / Fault Injection Panel */}
            <FaultInjectionDrawer
              device={selectedDevice}
              pendingCommand={selectedDevice ? pendingCommands[selectedDevice.deviceId] : null}
              onCommand={handleSendCommand}
            />

            <AnalyticsPanel
              device={selectedDevice}
              history={selectedDeviceId ? telemetryByDevice[selectedDeviceId] : []}
              commands={selectedDeviceId ? commandsByDevice[selectedDeviceId] : []}
              loading={historyLoading}
              isDark={isDark}
            />
          </div>

          {/* Right 4 cols: Live Alert Feed */}
          <div className="xl:col-span-4">
            <AlertFeed alerts={alerts} />
          </div>
        </div>
      </main>

      <ToastContainer toasts={toasts} onDismiss={dismissToast} />
    </div>
  );
}
