import React, { useMemo } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { MapContainer, TileLayer, Marker, Popup } from 'react-leaflet';
import { MapPin } from 'lucide-react';

const TASHKENT_CENTER = [41.3111, 69.2797];
const DEFAULT_ZOOM = 12;

function resolveMarkerSeverity(device) {
  const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
  const waterLevel = typeof device.waterLevel === 'number' ? device.waterLevel : null;
  const hasFault = Boolean(device.sensorError) || (typeof device.tds === 'number' && device.tds > 80);

  if (!isOnline || hasFault || (waterLevel !== null && waterLevel < 15)) {
    return {
      key: 'red',
      fill: '#f43f5e',
      ring: 'rgba(244, 63, 94, 0.35)',
      label: !isOnline ? 'Offline' : hasFault ? 'Active Fault' : 'Critical Water',
    };
  }
  if (waterLevel !== null && waterLevel < 35) {
    return {
      key: 'amber',
      fill: '#f59e0b',
      ring: 'rgba(245, 158, 11, 0.35)',
      label: 'Low Water',
    };
  }
  return {
    key: 'green',
    fill: '#10b981',
    ring: 'rgba(16, 185, 129, 0.35)',
    label: waterLevel === null ? 'Initializing' : 'Healthy',
  };
}

const ICON_CACHE = {};

function getCustomMarkerIcon(severity, selected) {
  const cacheKey = `${severity.key}-${selected ? 'sel' : 'def'}`;
  if (ICON_CACHE[cacheKey]) {
    return ICON_CACHE[cacheKey];
  }

  const size = selected ? 26 : 20;
  const halo = selected ? `0 0 0 6px ${severity.ring}, 0 0 0 2px #0ea5e9` : `0 0 0 5px ${severity.ring}`;

  const icon = L.divIcon({
    className: 'custom-iot-marker',
    html: `<div style="
      width:${size}px;
      height:${size}px;
      border-radius:9999px;
      background:${severity.fill};
      border:3px solid #ffffff;
      box-shadow:${halo}, 0 4px 10px rgba(0,0,0,0.35);
      transition:transform 0.2s ease;
    "></div>`,
    iconSize: [size, size],
    iconAnchor: [size / 2, size / 2],
    popupAnchor: [0, -size / 2 - 4],
  });

  ICON_CACHE[cacheKey] = icon;
  return icon;
}

export default function FleetMap({ devices, selectedDeviceId, onSelect }) {
  const mappableDevices = useMemo(
    () =>
      devices.filter(
        (d) => Number.isFinite(d.latitude) && Number.isFinite(d.longitude)
      ),
    [devices]
  );

  return (
    <section className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/80 shadow-sm overflow-hidden">
      <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 border-b border-slate-100 dark:border-slate-800">
        <div className="flex items-center gap-2">
          <MapPin className="h-4 w-4 text-sky-500" />
          <div>
            <h2 className="text-sm font-bold text-slate-900 dark:text-white">
              Live Tashkent Fleet Map
            </h2>
            <p className="text-[11px] text-slate-500 dark:text-slate-400">
              Click any marker to inspect live status and open its analytics panel
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-3 text-[11px] font-medium text-slate-600 dark:text-slate-300">
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-full bg-emerald-500" />
            Online &ge; 35%
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-full bg-amber-500" />
            15–35% Water
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="h-2.5 w-2.5 rounded-full bg-rose-500" />
            Offline / &lt; 15% / Fault
          </span>
        </div>
      </div>

      <div className="relative z-0 h-80 sm:h-[360px] w-full">
        <MapContainer
          center={TASHKENT_CENTER}
          zoom={DEFAULT_ZOOM}
          scrollWheelZoom={false}
          className="h-full w-full"
        >
          <TileLayer
            attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>'
            url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
          />

          {mappableDevices.map((device) => {
            const severity = resolveMarkerSeverity(device);
            const isSelected = device.deviceId === selectedDeviceId;
            const icon = getCustomMarkerIcon(severity, isSelected);
            const isOnline = (device.status || '').toUpperCase() === 'ONLINE';
            const water = typeof device.waterLevel === 'number' ? `${device.waterLevel.toFixed(1)}%` : '—';
            const tds = typeof device.tds === 'number' ? `${device.tds.toFixed(1)} ppm` : '—';
            const revenue = `${(device.dailyRevenueUzs || 0).toLocaleString()} UZS`;

            return (
              <Marker
                key={device.deviceId}
                position={[device.latitude, device.longitude]}
                icon={icon}
                eventHandlers={{
                  click: () => onSelect(device.deviceId),
                }}
              >
                <Popup>
                  <div className="min-w-[180px] text-slate-900 space-y-1.5">
                    <div className="flex items-center justify-between gap-2">
                      <strong className="text-sm">{device.deviceId}</strong>
                      <span
                        className={`rounded-full px-2 py-0.5 text-[10px] font-bold ${
                          isOnline ? 'bg-emerald-100 text-emerald-700' : 'bg-rose-100 text-rose-700'
                        }`}
                      >
                        {isOnline ? 'ONLINE' : 'OFFLINE'}
                      </span>
                    </div>
                    <div className="text-xs text-slate-500">{device.location || 'Tashkent'}</div>
                    <div className="grid grid-cols-2 gap-1.5 pt-1 text-xs border-t border-slate-200">
                      <div>
                        <span className="text-slate-500">Water:</span> <strong>{water}</strong>
                      </div>
                      <div>
                        <span className="text-slate-500">TDS:</span> <strong>{tds}</strong>
                      </div>
                      <div className="col-span-2">
                        <span className="text-slate-500">Revenue:</span> <strong>{revenue}</strong>
                      </div>
                    </div>
                  </div>
                </Popup>
              </Marker>
            );
          })}
        </MapContainer>
      </div>
    </section>
  );
}
