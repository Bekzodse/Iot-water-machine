const API_BASE = (import.meta.env.VITE_API_URL || '').replace(/\/$/, '');

async function request(path, options = {}) {
  const response = await fetch(`${API_BASE}${path}`, {
    headers: {
      'Content-Type': 'application/json',
      ...(options.headers || {}),
    },
    ...options,
  });

  if (!response.ok) {
    let errorMessage = `HTTP ${response.status}`;
    try {
      const data = await response.json();
      if (data?.message) {
        errorMessage = data.message;
      }
    } catch {
      // ignore non-JSON error body
    }
    throw new Error(errorMessage);
  }

  return response.json();
}

export function fetchDevices() {
  return request('/api/devices');
}

export function fetchDeviceTelemetry(deviceId, limit = 30) {
  return request(`/api/devices/${encodeURIComponent(deviceId)}/telemetry?limit=${limit}`);
}

export function fetchDeviceAnalytics(deviceId) {
  return request(`/api/devices/${encodeURIComponent(deviceId)}/analytics`);
}

export function fetchDeviceCommands(deviceId, limit = 10) {
  return request(`/api/devices/${encodeURIComponent(deviceId)}/commands?limit=${limit}`);
}

export function fetchAlerts(limit = 20) {
  return request(`/api/alerts?limit=${limit}`);
}

export function sendDeviceCommand(deviceId, action) {
  return request(`/api/devices/${encodeURIComponent(deviceId)}/command`, {
    method: 'POST',
    body: JSON.stringify({ action }),
  });
}
