import React from 'react';
import { Bell, Droplets, WifiOff, FlaskConical, AlertOctagon, AlertTriangle, CheckCircle2 } from 'lucide-react';

const ALERT_STYLES = {
  LOW_WATER: {
    icon: Droplets,
    badge: 'bg-amber-500/15 text-amber-700 dark:text-amber-300 ring-amber-500/30',
    iconColor: 'text-amber-500',
  },
  DEVICE_OFFLINE: {
    icon: WifiOff,
    badge: 'bg-rose-500/15 text-rose-700 dark:text-rose-300 ring-rose-500/30',
    iconColor: 'text-rose-500',
  },
  HIGH_TDS: {
    icon: FlaskConical,
    badge: 'bg-purple-500/15 text-purple-700 dark:text-purple-300 ring-purple-500/30',
    iconColor: 'text-purple-500',
  },
  SENSOR_FAULT: {
    icon: AlertOctagon,
    badge: 'bg-orange-500/15 text-orange-700 dark:text-orange-300 ring-orange-500/30',
    iconColor: 'text-orange-500',
  },
};

function formatAlertTime(iso) {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString([], {
    month: 'short',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });
}

export default function AlertFeed({ alerts }) {
  return (
    <aside className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 shadow-sm flex flex-col max-h-[760px]">
      <div className="flex items-center justify-between gap-2 px-5 py-4 border-b border-slate-100 dark:border-slate-800">
        <div className="flex items-center gap-2">
          <Bell className="h-4 w-4 text-rose-500" />
          <h2 className="text-base font-bold text-slate-900 dark:text-white">Live Alert Feed</h2>
        </div>
        <span className="rounded-full bg-slate-100 dark:bg-slate-800 px-2.5 py-0.5 text-xs font-semibold text-slate-600 dark:text-slate-300">
          {alerts.length}
        </span>
      </div>

      <div className="flex-1 overflow-y-auto p-4 space-y-3">
        {alerts.length === 0 ? (
          <div className="py-12 text-center">
            <CheckCircle2 className="mx-auto h-9 w-9 text-emerald-500/70" />
            <p className="mt-2 text-sm font-medium text-slate-700 dark:text-slate-300">
              No alerts recorded
            </p>
            <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400">
              Real-time alerts from MQTT &amp; backend rules will appear here automatically.
            </p>
          </div>
        ) : (
          alerts.map((alert) => {
            const meta = ALERT_STYLES[alert.type] || {
              icon: AlertTriangle,
              badge: 'bg-slate-500/15 text-slate-700 dark:text-slate-300 ring-slate-500/30',
              iconColor: 'text-slate-500',
            };
            const Icon = meta.icon;
            const resolved = Boolean(alert.resolved);

            return (
              <div
                key={alert.id ?? `${alert.deviceId}-${alert.type}-${alert.createdAt}`}
                className={`rounded-xl border p-3.5 transition-colors ${
                  resolved
                    ? 'border-slate-100 dark:border-slate-800/70 bg-slate-50/60 dark:bg-slate-950/30 opacity-75'
                    : 'border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-950/60'
                }`}
              >
                <div className="flex items-start gap-2.5">
                  <div className={`mt-0.5 shrink-0 ${meta.iconColor}`}>
                    <Icon className="h-4 w-4" />
                  </div>
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center justify-between gap-1.5">
                      <span
                        className={`inline-flex items-center rounded-md px-2 py-0.5 text-[10px] font-bold uppercase tracking-wide ring-1 ${meta.badge}`}
                      >
                        {alert.type}
                      </span>
                      <span
                        className={`text-[10px] font-semibold uppercase tracking-wide ${
                          resolved
                            ? 'text-emerald-600 dark:text-emerald-400'
                            : 'text-rose-600 dark:text-rose-400'
                        }`}
                      >
                        {resolved ? 'Resolved' : 'Active'}
                      </span>
                    </div>

                    <p className="mt-1.5 text-xs font-medium text-slate-800 dark:text-slate-200 leading-relaxed">
                      {alert.message}
                    </p>

                    <div className="mt-2 flex items-center justify-between gap-2 text-[11px] text-slate-500 dark:text-slate-400">
                      <span className="font-mono font-semibold text-slate-700 dark:text-slate-300">
                        {alert.deviceId}
                      </span>
                      <span className="tabular-nums">{formatAlertTime(alert.createdAt)}</span>
                    </div>
                  </div>
                </div>
              </div>
            );
          })
        )}
      </div>
    </aside>
  );
}
