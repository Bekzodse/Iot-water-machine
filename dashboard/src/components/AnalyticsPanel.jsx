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
import { Activity, Droplets, FlaskConical } from 'lucide-react';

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

export default function AnalyticsPanel({ device, history, loading, isDark }) {
  if (!device) {
    return (
      <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 p-8 text-center">
        <Activity className="mx-auto h-8 w-8 text-slate-400" />
        <p className="mt-2 text-sm text-slate-500 dark:text-slate-400">
          Select a vending machine card above to inspect its live telemetry history.
        </p>
      </section>
    );
  }

  const chartData = (history || []).map((point) => ({
    time: formatShortTime(point.timestamp),
    waterLevel: typeof point.waterLevel === 'number' ? Number(point.waterLevel.toFixed(2)) : 0,
    tds: typeof point.tds === 'number' ? Number(point.tds.toFixed(2)) : 0,
  }));

  const gridColor = isDark ? '#1e293b' : '#e2e8f0';
  const axisColor = isDark ? '#94a3b8' : '#64748b';
  const tooltipStyle = {
    backgroundColor: isDark ? '#0f172a' : '#ffffff',
    borderColor: isDark ? '#334155' : '#cbd5e1',
    borderRadius: '0.75rem',
    fontSize: '12px',
    color: isDark ? '#f8fafc' : '#0f172a',
  };

  return (
    <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 p-5 shadow-sm">
      <div className="flex flex-wrap items-center justify-between gap-3 pb-4 border-b border-slate-100 dark:border-slate-800">
        <div>
          <div className="flex items-center gap-2">
            <Activity className="h-4 w-4 text-sky-500" />
            <h2 className="text-base font-bold text-slate-900 dark:text-white">
              Live Analytics — {device.deviceId}
            </h2>
          </div>
          <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400">
            {device.location || 'Campus Kiosk'} • Last {chartData.length} / 30 readings (updates live via WebSocket)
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
        <div className="mt-5 grid grid-cols-1 lg:grid-cols-2 gap-6">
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
                  <Tooltip contentStyle={tooltipStyle} formatter={(val) => [`${val}%`, 'Water Level']} />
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
                  <YAxis domain={[0, 'auto']} stroke={axisColor} tick={{ fontSize: 10 }} />
                  <Tooltip contentStyle={tooltipStyle} formatter={(val) => [`${val} ppm`, 'TDS']} />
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
    </section>
  );
}
