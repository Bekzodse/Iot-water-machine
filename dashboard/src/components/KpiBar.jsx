import React from 'react';
import { Server, Wifi, Droplets, Banknote, AlertTriangle } from 'lucide-react';

export default function KpiBar({ devices, activeAlertCount }) {
  const totalMachines = devices.length;
  const onlineCount = devices.filter((d) => (d.status || '').toUpperCase() === 'ONLINE').length;
  const lockedCount = devices.filter((d) => Boolean(d.locked)).length;
  const totalLitersSold = devices.reduce((sum, d) => sum + (Number(d.litersSold) || 0), 0);
  const totalRevenueUzs = devices.reduce((sum, d) => sum + (Number(d.dailyRevenueUzs) || 0), 0);

  const cards = [
    {
      label: 'Total Machines',
      value: totalMachines,
      sub: lockedCount > 0 ? `${lockedCount} currently locked` : 'All kiosks unlocked',
      icon: Server,
      accent: 'text-sky-500 bg-sky-500/10 ring-sky-500/20',
    },
    {
      label: 'Online Count',
      value: `${onlineCount} / ${totalMachines}`,
      sub: onlineCount === totalMachines && totalMachines > 0 ? '100% fleet reachable' : `${totalMachines - onlineCount} offline`,
      icon: Wifi,
      accent:
        onlineCount === totalMachines && totalMachines > 0
          ? 'text-emerald-500 bg-emerald-500/10 ring-emerald-500/20'
          : 'text-amber-500 bg-amber-500/10 ring-amber-500/20',
    },
    {
      label: 'Total Liters Sold',
      value: `${totalLitersSold.toLocaleString(undefined, { maximumFractionDigits: 1 })} L`,
      sub: 'Cumulative across all kiosks',
      icon: Droplets,
      accent: 'text-cyan-500 bg-cyan-500/10 ring-cyan-500/20',
    },
    {
      label: 'Total Fleet Revenue',
      value: `${totalRevenueUzs.toLocaleString()} UZS`,
      sub: 'Live sales @ 500 UZS / L',
      icon: Banknote,
      accent: 'text-emerald-500 bg-emerald-500/10 ring-emerald-500/20',
    },
    {
      label: 'Active Alerts',
      value: activeAlertCount,
      sub: activeAlertCount > 0 ? 'Requires operator attention' : 'All systems nominal',
      icon: AlertTriangle,
      accent:
        activeAlertCount > 0
          ? 'text-rose-500 bg-rose-500/10 ring-rose-500/20'
          : 'text-emerald-500 bg-emerald-500/10 ring-emerald-500/20',
      highlightValue: activeAlertCount > 0 ? 'text-rose-600 dark:text-rose-400' : '',
    },
  ];

  return (
    <section className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-5 gap-4">
      {cards.map((card) => {
        const Icon = card.icon;
        return (
          <div
            key={card.label}
            className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 p-4 shadow-sm transition-colors"
          >
            <div className="flex items-start justify-between gap-2.5">
              <div className="min-w-0">
                <p className="text-[11px] font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400 truncate">
                  {card.label}
                </p>
                <p
                  className={`mt-1.5 text-xl font-bold tracking-tight text-slate-900 dark:text-white truncate ${
                    card.highlightValue || ''
                  }`}
                >
                  {card.value}
                </p>
                <p className="mt-1 text-[11px] text-slate-500 dark:text-slate-400 truncate">
                  {card.sub}
                </p>
              </div>
              <div className={`rounded-xl p-2 ring-1 shrink-0 ${card.accent}`}>
                <Icon className="h-4 w-4" />
              </div>
            </div>
          </div>
        );
      })}
    </section>
  );
}
