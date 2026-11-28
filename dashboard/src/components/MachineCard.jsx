import React from 'react';
import {
  MapPin,
  Lock,
  Unlock,
  RotateCw,
  Droplets,
  Thermometer,
  FlaskConical,
  Gauge,
  Loader2,
  Clock,
  Banknote,
  CheckCircle2,
  XCircle,
  AlertOctagon,
  DatabaseBackup,
} from 'lucide-react';

function getWaterBarStyle(level) {
  if (level === null) {
    return {
      bar: 'bg-slate-400',
      text: 'text-slate-500 dark:text-slate-400',
    };
  }
  if (level < 15) {
    return {
      bar: 'bg-rose-500',
      text: 'text-rose-600 dark:text-rose-400',
    };
  }
  if (level < 35) {
    return {
      bar: 'bg-amber-400',
      text: 'text-amber-600 dark:text-amber-400',
    };
  }
  return {
    bar: 'bg-sky-500',
    text: 'text-sky-600 dark:text-sky-400',
  };
}

function formatTimeLeft(device, waterLevel) {
  const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
  if (!isOnline) return 'Offline';
  if (device.locked) return 'Paused / Locked';
  if (waterLevel !== null && waterLevel <= 0) return 'Empty (Refill needed)';
  if (typeof device.estimatedHoursRemaining !== 'number') return 'Calculating...';
  const hrs = device.estimatedHoursRemaining;
  if (hrs <= 0) return 'Empty (Refill needed)';
  if (hrs < 0.1) {
    const mins = Math.max(1, Math.round(hrs * 60));
    return `~${hrs.toFixed(2)} hrs (~${mins}m)`;
  }
  return `~${hrs.toFixed(1)} hrs`;
}

export default function MachineCard({
  device,
  selected,
  pendingCommand,
  recentAck,
  onSelect,
  onCommand,
}) {
  const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
  const isLocked = Boolean(device.locked);
  const hasSensorError = Boolean(device.sensorError);
  const waterLevel =
    typeof device.waterLevel === 'number'
      ? Math.max(0, Math.min(100, device.waterLevel))
      : null;
  const tds = typeof device.tds === 'number' ? device.tds : null;
  const temperature = typeof device.temperature === 'number' ? device.temperature : null;
  const litersSold = typeof device.litersSold === 'number' ? device.litersSold : 0;
  const revenueUzs = typeof device.dailyRevenueUzs === 'number' ? device.dailyRevenueUzs : 0;
  const bufferedCount = typeof device.bufferedRecordsCount === 'number' ? device.bufferedRecordsCount : 0;
  const waterStyle = getWaterBarStyle(waterLevel);
  const estimatedLiters = waterLevel !== null ? Math.round((waterLevel / 100) * 500) : null;
  const controlsDisabled = !isOnline || Boolean(pendingCommand);

  const handleActionClick = (event, action) => {
    event.stopPropagation();
    onCommand(device.deviceId, action);
  };

  const lockAction = isLocked ? 'UNLOCK' : 'LOCK';
  const isLockPending = pendingCommand?.action === 'LOCK' || pendingCommand?.action === 'UNLOCK';
  const isRebootPending = pendingCommand?.action === 'REBOOT';
  const isRefillPending = pendingCommand?.action === 'REFILL';

  return (
    <div
      role="button"
      tabIndex={0}
      onClick={() => onSelect(device.deviceId)}
      onKeyDown={(e) => {
        if (e.target !== e.currentTarget) return;
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onSelect(device.deviceId);
        }
      }}
      className={`group rounded-2xl border p-5 transition-all cursor-pointer select-none ${
        selected
          ? 'border-sky-500 bg-white dark:bg-slate-900 shadow-lg shadow-sky-500/10 ring-2 ring-sky-500/30'
          : 'border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/75 hover:border-slate-300 dark:hover:border-slate-700 shadow-sm'
      }`}
    >
      {/* Header: Device ID, Location, Status Badge */}
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <h3 className="text-base font-bold text-slate-900 dark:text-white truncate">
              {device.deviceId}
            </h3>
            {selected && (
              <span className="rounded-md bg-sky-500/10 px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-sky-600 dark:text-sky-400">
                Inspecting
              </span>
            )}
          </div>
          <p className="mt-0.5 flex items-center gap-1 text-xs text-slate-500 dark:text-slate-400 truncate">
            <MapPin className="h-3.5 w-3.5 shrink-0" />
            <span className="truncate">{device.location || 'Tashkent'}</span>
          </p>
        </div>

        {/* Live ONLINE / OFFLINE Badge */}
        <span
          className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold shrink-0 ${
            isOnline
              ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-400 ring-1 ring-emerald-500/30'
              : 'bg-rose-500/15 text-rose-700 dark:text-rose-400 ring-1 ring-rose-500/30'
          }`}
        >
          <span className="relative flex h-2 w-2">
            {isOnline && (
              <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400 opacity-75" />
            )}
            <span
              className={`relative inline-flex h-2 w-2 rounded-full ${
                isOnline ? 'bg-emerald-500' : 'bg-rose-500'
              }`}
            />
          </span>
          {isOnline ? 'ONLINE' : 'OFFLINE'}
        </span>
      </div>

      {/* Inline Status Badges (Sensor Fault / Buffered Recovery / Executed ACK) */}
      {(hasSensorError || bufferedCount > 0 || recentAck) && (
        <div className="mt-2.5 flex flex-wrap gap-1.5">
          {hasSensorError && (
            <span className="inline-flex items-center gap-1 rounded-md bg-rose-500/15 px-2 py-0.5 text-[10px] font-bold text-rose-700 dark:text-rose-300 ring-1 ring-rose-500/30">
              <AlertOctagon className="h-3 w-3" />
              Sensor Fault
            </span>
          )}
          {bufferedCount > 0 && (
            <span className="inline-flex items-center gap-1 rounded-md bg-cyan-500/15 px-2 py-0.5 text-[10px] font-semibold text-cyan-700 dark:text-cyan-300 ring-1 ring-cyan-500/30">
              <DatabaseBackup className="h-3 w-3" />
              {bufferedCount} Buffered Recovered
            </span>
          )}
          {recentAck && (
            <span
              className={`inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[10px] font-bold ring-1 ${
                recentAck.status === 'EXECUTED'
                  ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 ring-emerald-500/30'
                  : 'bg-rose-500/15 text-rose-700 dark:text-rose-300 ring-rose-500/30'
              }`}
            >
              {recentAck.status === 'EXECUTED' ? (
                <CheckCircle2 className="h-3 w-3" />
              ) : (
                <XCircle className="h-3 w-3" />
              )}
              {recentAck.action}: {recentAck.status === 'EXECUTED' ? 'Executed' : 'Failed'}
            </span>
          )}
        </div>
      )}

      {/* Visual Water Level Progress Bar */}
      <div className="mt-4">
        <div className="flex items-baseline justify-between text-xs mb-1.5">
          <span className="font-medium text-slate-600 dark:text-slate-300 flex items-center gap-1.5">
            <Droplets className="h-3.5 w-3.5 text-sky-500" />
            Tank Level
          </span>
          <span className={`font-bold tabular-nums ${waterStyle.text}`}>
            {waterLevel !== null ? (
              <>
                {waterLevel.toFixed(1)}%{' '}
                <span className="font-normal text-slate-400 dark:text-slate-500">
                  (~{estimatedLiters}L)
                </span>
              </>
            ) : (
              '—'
            )}
          </span>
        </div>
        <div className="h-2.5 w-full overflow-hidden rounded-full bg-slate-200 dark:bg-slate-800">
          <div
            className={`h-full rounded-full transition-all duration-500 ease-out ${waterStyle.bar}`}
            style={{ width: `${waterLevel !== null ? waterLevel : 0}%` }}
          />
        </div>
      </div>

      {/* Live Metrics Grid */}
      <div className="mt-3.5 grid grid-cols-2 gap-2 text-xs">
        <div className="rounded-xl bg-slate-50 dark:bg-slate-800/60 px-3 py-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            <FlaskConical className="h-3.5 w-3.5" />
            TDS
          </span>
          <p
            className={`mt-0.5 text-sm font-semibold tabular-nums ${
              tds !== null && tds > 80
                ? 'text-rose-600 dark:text-rose-400'
                : 'text-slate-900 dark:text-slate-100'
            }`}
          >
            {tds !== null ? `${tds.toFixed(1)} ppm` : '—'}
          </p>
        </div>

        <div className="rounded-xl bg-slate-50 dark:bg-slate-800/60 px-3 py-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            <Thermometer className="h-3.5 w-3.5" />
            Temperature
          </span>
          <p
            className={`mt-0.5 text-sm font-semibold tabular-nums ${
              hasSensorError
                ? 'text-rose-600 dark:text-rose-400'
                : 'text-slate-900 dark:text-slate-100'
            }`}
          >
            {temperature !== null ? `${temperature.toFixed(1)} °C` : '—'}
          </p>
        </div>

        <div className="rounded-xl bg-slate-50 dark:bg-slate-800/60 px-3 py-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            <Gauge className="h-3.5 w-3.5" />
            Total Sold
          </span>
          <p className="mt-0.5 text-sm font-semibold tabular-nums text-slate-900 dark:text-slate-100">
            {litersSold.toFixed(1)} L
          </p>
        </div>

        <div className="rounded-xl bg-slate-50 dark:bg-slate-800/60 px-3 py-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            {isLocked ? <Lock className="h-3.5 w-3.5" /> : <Unlock className="h-3.5 w-3.5" />}
            Lock Status
          </span>
          <p
            className={`mt-0.5 text-sm font-semibold ${
              isLocked
                ? 'text-amber-600 dark:text-amber-400'
                : 'text-emerald-600 dark:text-emerald-400'
            }`}
          >
            {isLocked ? 'Locked' : 'Unlocked'}
          </p>
        </div>
      </div>

      {/* Predictive Forecast & Revenue Strip */}
      <div className="mt-2.5 rounded-xl border border-slate-100 dark:border-slate-800/80 bg-slate-50/70 dark:bg-slate-950/40 px-3 py-2 space-y-1 text-xs">
        <div className="flex items-center justify-between gap-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            <Clock className="h-3.5 w-3.5 text-sky-500" />
            Est. Time Left:
          </span>
          <span className="font-semibold text-slate-800 dark:text-slate-100 tabular-nums">
            {formatTimeLeft(device, waterLevel)}
          </span>
        </div>
        <div className="flex items-center justify-between gap-2">
          <span className="flex items-center gap-1 text-slate-500 dark:text-slate-400">
            <Banknote className="h-3.5 w-3.5 text-emerald-500" />
            Revenue:
          </span>
          <span className="font-semibold text-emerald-600 dark:text-emerald-400 tabular-nums">
            {revenueUzs.toLocaleString()} UZS
          </span>
        </div>
      </div>

      {/* Remote Control Actions (Closed-Loop ACK Pending Spinner) */}
      <div className="mt-3.5 pt-3 border-t border-slate-100 dark:border-slate-800 grid grid-cols-3 gap-2">
        <button
          type="button"
          disabled={controlsDisabled}
          onClick={(e) => handleActionClick(e, lockAction)}
          className={`inline-flex items-center justify-center gap-1 rounded-xl px-2 py-2 text-[11px] font-semibold transition-colors disabled:opacity-40 disabled:cursor-not-allowed ${
            isLocked
              ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 hover:bg-emerald-500/25'
              : 'bg-amber-500/15 text-amber-700 dark:text-amber-300 hover:bg-amber-500/25'
          }`}
        >
          {isLockPending ? (
            <>
              <Loader2 className="h-3.5 w-3.5 animate-spin shrink-0" />
              <span className="truncate">ACK...</span>
            </>
          ) : (
            <>
              {isLocked ? <Unlock className="h-3.5 w-3.5 shrink-0" /> : <Lock className="h-3.5 w-3.5 shrink-0" />}
              <span>{isLocked ? 'Unlock' : 'Lock'}</span>
            </>
          )}
        </button>

        <button
          type="button"
          disabled={controlsDisabled}
          onClick={(e) => handleActionClick(e, 'REBOOT')}
          className="inline-flex items-center justify-center gap-1 rounded-xl bg-slate-100 dark:bg-slate-800 px-2 py-2 text-[11px] font-semibold text-slate-700 dark:text-slate-200 hover:bg-slate-200 dark:hover:bg-slate-700 transition-colors disabled:opacity-40 disabled:cursor-not-allowed"
        >
          {isRebootPending ? (
            <>
              <Loader2 className="h-3.5 w-3.5 animate-spin shrink-0" />
              <span className="truncate">ACK...</span>
            </>
          ) : (
            <>
              <RotateCw className="h-3.5 w-3.5 shrink-0" />
              <span>Reboot</span>
            </>
          )}
        </button>

        <button
          type="button"
          disabled={controlsDisabled}
          onClick={(e) => handleActionClick(e, 'REFILL')}
          className="inline-flex items-center justify-center gap-1 rounded-xl bg-sky-500/15 px-2 py-2 text-[11px] font-semibold text-sky-700 dark:text-sky-300 hover:bg-sky-500/25 transition-colors disabled:opacity-40 disabled:cursor-not-allowed"
        >
          {isRefillPending ? (
            <>
              <Loader2 className="h-3.5 w-3.5 animate-spin shrink-0" />
              <span className="truncate">ACK...</span>
            </>
          ) : (
            <>
              <Droplets className="h-3.5 w-3.5 shrink-0" />
              <span>Refill</span>
            </>
          )}
        </button>
      </div>
    </div>
  );
}
