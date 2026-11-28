import React from 'react';
import {
  ResponsiveContainer,
  AreaChart,
  Area,
  LineChart,
  Line,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip,
  ReferenceLine,
} from 'recharts';
import {
  Activity,
  Droplets,
  FlaskConical,
  Terminal,
  CheckCircle2,
  XCircle,
  Loader2,
  DatabaseBackup,
} from 'lucide-react';

function formatShortTime(iso) {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleTimeString([], {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });
}

export default function AnalyticsPanel({ device, history, commands, loading, isDark }) {
  if (!device) {
    return (
      <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 p-8 text-center">
        <Activity className="mx-auto h-8 w-8 text-slate-400" />
        <p className="mt-2 text-sm text-slate-500 dark:text-slate-400">
          Select a vending machine card or map marker to inspect its live telemetry history and command ACKs.
        </p>
      </section>
    );
  }

  const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
  const isLocked = Boolean(device.locked);

  const chartData = (history || []).map((point) => ({
    time: formatShortTime(point.timestamp),
    waterLevel: typeof point.waterLevel === 'number' ? Number(point.waterLevel.toFixed(2)) : null,
    tds: typeof point.tds === 'number' ? Number(point.tds.toFixed(2)) : null,
    buffered: Boolean(point.buffered),
  }));

  const bufferedInChart = chartData.filter((p) => p.buffered).length;
  const gridColor = isDark ? '#1e293b' : '#e2e8f0';
  const axisColor = isDark ? '#94a3b8' : '#64748b';
  const tooltipStyle = {
    backgroundColor: isDark ? '#0f172a' : '#ffffff',
    borderColor: isDark ? '#334155' : '#cbd5e1',
    borderRadius: '0.75rem',
    fontSize: '12px',
    color: isDark ? '#f8fafc' : '#0f172a',
  };
  const tooltipLabelStyle = {
    color: isDark ? '#cbd5e1' : '#334155',
    fontWeight: 600,
  };

  return (
    <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 p-5 shadow-sm space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3 pb-4 border-b border-slate-100 dark:border-slate-800">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <Activity className="h-4 w-4 text-sky-500" />
            <h2 className="text-base font-bold text-slate-900 dark:text-white">
              Live Analytics — {device.deviceId}
            </h2>
            {bufferedInChart > 0 && (
              <span className="inline-flex items-center gap-1 rounded-full bg-cyan-500/15 px-2.5 py-0.5 text-[11px] font-semibold text-cyan-700 dark:text-cyan-300 ring-1 ring-cyan-500/30">
                <DatabaseBackup className="h-3 w-3" />
                {bufferedInChart} Buffered in Chart
              </span>
            )}
          </div>
          <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400">
            {device.location || 'Tashkent'} • Last {chartData.length} / 30 readings
            {isOnline && !isLocked && typeof device.consumptionRateLitersPerHour === 'number'
              ? ` • Rate: ${device.consumptionRateLitersPerHour.toFixed(1)} L/h`
              : !isOnline
              ? ' • Offline'
              : isLocked
              ? ' • Dispensing Paused (Locked)'
              : ''}
          </p>
        </div>

        <div className="flex items-center gap-2 text-xs">
          <span className="rounded-lg bg-sky-500/10 px-2.5 py-1 font-semibold text-sky-600 dark:text-sky-400">
            Water: {typeof device.waterLevel === 'number' ? `${device.waterLevel.toFixed(1)}%` : '—'}
          </span>
          <span className="rounded-lg bg-violet-500/10 px-2.5 py-1 font-semibold text-violet-600 dark:text-violet-400">
            TDS: {typeof device.tds === 'number' ? `${device.tds.toFixed(1)} ppm` : '—'}
          </span>
        </div>
      </div>

      {loading && chartData.length === 0 ? (
        <div className="py-12 text-center text-sm text-slate-500 dark:text-slate-400">
          Loading telemetry history...
        </div>
      ) : chartData.length === 0 ? (
        <div className="py-12 text-center text-sm text-slate-500 dark:text-slate-400">
          Waiting for incoming telemetry readings for {device.deviceId}...
        </div>
      ) : (
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
          {/* Water Level Area Chart */}
          <div className="rounded-xl border border-slate-100 dark:border-slate-800/80 bg-slate-50/50 dark:bg-slate-950/40 p-4">
            <div className="mb-3 flex items-center justify-between">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-600 dark:text-slate-300 flex items-center gap-1.5">
                <Droplets className="h-3.5 w-3.5 text-sky-500" />
                Water Level (%)
              </h3>
              <span className="text-[11px] text-rose-500 font-medium">Alert &lt; 15%</span>
            </div>
            <div className="h-56 w-full">
              <ResponsiveContainer width="100%" height="100%">
                <AreaChart data={chartData} margin={{ top: 8, right: 8, left: -16, bottom: 0 }}>
                  <defs>
                    <linearGradient id="waterGradient" x1="0" y1="0" x2="0" y2="1">
                      <stop offset="5%" stopColor="#0ea5e9" stopOpacity={0.45} />
                      <stop offset="95%" stopColor="#0ea5e9" stopOpacity={0.02} />
                    </linearGradient>
                  </defs>
                  <CartesianGrid strokeDasharray="3 3" stroke={gridColor} />
                  <XAxis dataKey="time" stroke={axisColor} tick={{ fontSize: 10 }} minTickGap={24} />
                  <YAxis domain={[0, 100]} stroke={axisColor} tick={{ fontSize: 10 }} unit="%" />
                  <Tooltip
                    contentStyle={tooltipStyle}
                    labelStyle={tooltipLabelStyle}
                    formatter={(val, _name, item) => [
                      val == null ? '—' : `${val}%${item?.payload?.buffered ? ' (Buffered)' : ''}`,
                      'Water Level',
                    ]}
                  />
                  <ReferenceLine y={15} stroke="#f43f5e" strokeDasharray="4 4" />
                  <Area
                    type="monotone"
                    dataKey="waterLevel"
                    stroke="#0ea5e9"
                    strokeWidth={2.2}
                    fill="url(#waterGradient)"
                    isAnimationActive={false}
                  />
                </AreaChart>
              </ResponsiveContainer>
            </div>
          </div>

          {/* TDS Line Chart */}
          <div className="rounded-xl border border-slate-100 dark:border-slate-800/80 bg-slate-50/50 dark:bg-slate-950/40 p-4">
            <div className="mb-3 flex items-center justify-between">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-600 dark:text-slate-300 flex items-center gap-1.5">
                <FlaskConical className="h-3.5 w-3.5 text-violet-500" />
                Water Quality — TDS (ppm)
              </h3>
              <span className="text-[11px] text-amber-500 font-medium">Alert &gt; 80 ppm</span>
            </div>
            <div className="h-56 w-full">
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={chartData} margin={{ top: 8, right: 8, left: -12, bottom: 0 }}>
                  <CartesianGrid strokeDasharray="3 3" stroke={gridColor} />
                  <XAxis dataKey="time" stroke={axisColor} tick={{ fontSize: 10 }} minTickGap={24} />
                  <YAxis
                    domain={[0, (dataMax) => Math.max(100, Math.ceil((dataMax || 0) * 1.15))]}
                    stroke={axisColor}
                    tick={{ fontSize: 10 }}
                  />
                  <Tooltip
                    contentStyle={tooltipStyle}
                    labelStyle={tooltipLabelStyle}
                    formatter={(val, _name, item) => [
                      val == null ? '—' : `${val} ppm${item?.payload?.buffered ? ' (Buffered)' : ''}`,
                      'TDS',
                    ]}
                  />
                  <ReferenceLine y={80} stroke="#f59e0b" strokeDasharray="4 4" />
                  <Line
                    type="monotone"
                    dataKey="tds"
                    stroke="#8b5cf6"
                    strokeWidth={2.2}
                    dot={{ r: 2.5, fill: '#8b5cf6' }}
                    activeDot={{ r: 5 }}
                    isAnimationActive={false}
                  />
                </LineChart>
              </ResponsiveContainer>
            </div>
          </div>
        </div>
      )}

      {/* Compact Recent Command ACK History */}
      <div className="pt-4 border-t border-slate-100 dark:border-slate-800">
        <div className="mb-2.5 flex items-center justify-between">
          <h3 className="text-xs font-bold uppercase tracking-wider text-slate-500 dark:text-slate-400 flex items-center gap-1.5">
            <Terminal className="h-3.5 w-3.5 text-sky-500" />
            Recent Command ACK History ({device.deviceId})
          </h3>
          <span className="text-[11px] text-slate-400">Closed-loop MQTT /topic/acks</span>
        </div>

        {!commands || commands.length === 0 ? (
          <p className="text-xs text-slate-500 dark:text-slate-400 py-2">
            No remote commands dispatched to {device.deviceId} yet.
          </p>
        ) : (
          <div className="divide-y divide-slate-100 dark:divide-slate-800/80 rounded-xl border border-slate-100 dark:border-slate-800 bg-slate-50/40 dark:bg-slate-950/30">
            {commands.slice(0, 6).map((cmd) => {
              const status = (cmd.status || 'PENDING').toUpperCase();
              const isExecuted = status === 'EXECUTED';
              const isFailed = status === 'FAILED';
              return (
                <div
                  key={cmd.commandId}
                  className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 text-xs"
                >
                  <div className="flex flex-wrap items-center gap-2 min-w-0">
                    <span className="font-mono font-bold text-slate-800 dark:text-slate-100">
                      {cmd.action}
                    </span>
                    <span className="font-mono text-[10px] text-slate-400">
                      #{String(cmd.commandId || '').slice(0, 8)}
                    </span>
                    {cmd.message && (
                      <span className="block sm:inline text-[11px] text-slate-500 dark:text-slate-400 truncate max-w-[260px]">
                        — {cmd.message}
                      </span>
                    )}
                  </div>

                  <div className="flex items-center gap-2 shrink-0">
                    <span className="text-[11px] tabular-nums text-slate-400">
                      {formatShortTime(cmd.executedAt || cmd.createdAt)}
                    </span>
                    <span
                      className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10px] font-bold ring-1 ${
                        isExecuted
                          ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 ring-emerald-500/30'
                          : isFailed
                          ? 'bg-rose-500/15 text-rose-700 dark:text-rose-300 ring-rose-500/30'
                          : 'bg-amber-500/15 text-amber-700 dark:text-amber-300 ring-amber-500/30'
                      }`}
                    >
                      {isExecuted ? (
                        <CheckCircle2 className="h-3 w-3" />
                      ) : isFailed ? (
                        <XCircle className="h-3 w-3" />
                      ) : (
                        <Loader2 className="h-3 w-3 animate-spin" />
                      )}
                      {status}
                    </span>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </section>
  );
}
