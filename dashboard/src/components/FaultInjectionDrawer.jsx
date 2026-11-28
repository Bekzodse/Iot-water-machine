import React, { useState } from 'react';
import {
  Zap,
  ChevronDown,
  ChevronUp,
  FlaskConical,
  AlertOctagon,
  WifiOff,
  Loader2,
  DatabaseBackup,
} from 'lucide-react';

const FAULT_ACTIONS = [
  {
    action: 'SIMULATE_TDS_SPIKE',
    label: 'Simulate TDS Spike',
    description: 'Sets TDS to 120–150 ppm for 3 cycles to trigger HIGH_TDS alert',
    icon: FlaskConical,
    classes:
      'border-purple-500/30 bg-purple-500/10 text-purple-700 dark:text-purple-300 hover:bg-purple-500/20',
  },
  {
    action: 'SIMULATE_SENSOR_FAULT',
    label: 'Simulate Sensor Fault',
    description: 'Sends temp -99°C + sensor_error=true for 2 cycles to trigger SENSOR_FAULT',
    icon: AlertOctagon,
    classes:
      'border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300 hover:bg-rose-500/20',
  },
  {
    action: 'SIMULATE_DROP',
    label: 'Simulate 20s Network Drop (Test Offline Buffer)',
    description: 'Disconnects MQTT for 20s, buffers telemetry to SQLite, then flushes with buffered=true',
    icon: WifiOff,
    classes:
      'border-sky-500/30 bg-sky-500/10 text-sky-700 dark:text-sky-300 hover:bg-sky-500/20',
  },
];

export default function FaultInjectionDrawer({
  device,
  pendingCommand,
  onCommand,
}) {
  const [open, setOpen] = useState(false);

  if (!device) return null;

  const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
  const isBusy = Boolean(pendingCommand);
  const bufferedCount = device.bufferedRecordsCount || 0;

  return (
    <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 shadow-sm overflow-hidden">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="w-full flex items-center justify-between gap-3 px-5 py-3.5 text-left hover:bg-slate-50 dark:hover:bg-slate-800/40 transition-colors"
      >
        <div className="flex items-center gap-2.5">
          <div className="rounded-lg bg-amber-500/15 p-1.5 text-amber-600 dark:text-amber-400">
            <Zap className="h-4 w-4" />
          </div>
          <div>
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="text-sm font-bold text-slate-900 dark:text-white">
                Demo / Fault Injection
              </h3>
              <span className="rounded-md bg-slate-100 dark:bg-slate-800 px-2 py-0.5 text-[11px] font-mono font-semibold text-slate-700 dark:text-slate-300">
                {device.deviceId}
              </span>
              {bufferedCount > 0 && (
                <span className="inline-flex items-center gap-1 rounded-full bg-cyan-500/15 px-2 py-0.5 text-[10px] font-semibold text-cyan-700 dark:text-cyan-300 ring-1 ring-cyan-500/30">
                  <DatabaseBackup className="h-3 w-3" />
                  {bufferedCount} Recovered from Offline Buffer
                </span>
              )}
            </div>
            <p className="text-[11px] text-slate-500 dark:text-slate-400">
              Inject controlled IoT anomalies and test Store-and-Forward offline recovery live
            </p>
          </div>
        </div>

        <span className="inline-flex items-center gap-1 text-xs font-semibold text-slate-500 dark:text-slate-400">
          {open ? 'Hide' : 'Expand'}
          {open ? <ChevronUp className="h-4 w-4" /> : <ChevronDown className="h-4 w-4" />}
        </span>
      </button>

      {open && (
        <div className="px-5 pb-5 pt-2 border-t border-slate-100 dark:border-slate-800">
          {!isOnline && (
            <p className="mb-3 rounded-xl bg-amber-500/10 px-3 py-2 text-xs font-medium text-amber-700 dark:text-amber-300">
              {device.deviceId} is currently OFFLINE — fault injection controls re-enable once it reconnects.
            </p>
          )}

          <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
            {FAULT_ACTIONS.map((item) => {
              const Icon = item.icon;
              const isThisPending = pendingCommand?.action === item.action;
              return (
                <button
                  key={item.action}
                  type="button"
                  disabled={!isOnline || isBusy}
                  onClick={() => onCommand(device.deviceId, item.action)}
                  className={`flex flex-col items-start gap-1.5 rounded-xl border p-3.5 text-left transition-colors disabled:opacity-45 disabled:cursor-not-allowed ${item.classes}`}
                >
                  <div className="flex items-center gap-2 text-xs font-bold">
                    {isThisPending ? (
                      <Loader2 className="h-4 w-4 animate-spin shrink-0" />
                    ) : (
                      <Icon className="h-4 w-4 shrink-0" />
                    )}
                    <span>{isThisPending ? 'Pending ACK...' : item.label}</span>
                  </div>
                  <p className="text-[11px] opacity-80 leading-snug">{item.description}</p>
                </button>
              );
            })}
          </div>
        </div>
      )}
    </section>
  );
}
