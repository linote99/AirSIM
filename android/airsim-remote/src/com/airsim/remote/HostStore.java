package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** Private storage for paired Android hosts. The VoWLAN secret is never displayed. */
public final class HostStore {
    private static final String FILE = "airsim_remote_hosts";
    private static final String HOSTS = "hosts";
    private static final String ACTIVE = "active";
    private static final Object LOCK = new Object();

    private final SharedPreferences preferences;

    public HostStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public List<RemoteHost> hosts() {
        synchronized (LOCK) {
            List<RemoteHost> result = new ArrayList<>();
            try {
                JSONArray saved = new JSONArray(preferences.getString(HOSTS, "[]"));
                for (int index = 0; index < saved.length(); index++) {
                    RemoteHost host = RemoteHost.fromJson(saved.getJSONObject(index));
                    if (host.usable()) result.add(host);
                }
            } catch (Exception ignored) {
                // A corrupt private record is treated as no pairing, never as a
                // reason to crash or expose its contents.
            }
            return result;
        }
    }

    public RemoteHost active() {
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            String active = preferences.getString(ACTIVE, "");
            for (RemoteHost host : values) if (host.agentId.equals(active)) return host;
            return values.isEmpty() ? null : values.get(0);
        }
    }

    public String activeId() {
        RemoteHost host = active();
        return host == null ? "" : host.agentId;
    }

    public void save(RemoteHost host) {
        if (host == null || !host.usable()) return;
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            values.removeIf(existing -> existing.agentId.equals(host.agentId));
            values.add(0, host);
            write(values);
            if (preferences.getString(ACTIVE, "").isEmpty()) {
                preferences.edit().putString(ACTIVE, host.agentId).apply();
            }
        }
    }

    public void setActive(String agentId) {
        synchronized (LOCK) {
            preferences.edit().putString(ACTIVE, agentId == null ? "" : agentId).apply();
        }
    }

    public void remove(String agentId) {
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            values.removeIf(host -> host.agentId.equals(agentId));
            write(values);
            if (agentId != null && agentId.equals(preferences.getString(ACTIVE, ""))) {
                preferences.edit().putString(ACTIVE,
                        values.isEmpty() ? "" : values.get(0).agentId).apply();
            }
        }
    }

    public void updateHealth(String agentId, AirSIMApi.Health health) {
        if (agentId == null || health == null) return;
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            for (RemoteHost host : values) {
                if (!host.agentId.equals(agentId)) continue;
                if (health.deviceName != null && !health.deviceName.isBlank()) {
                    host.name = health.deviceName;
                }
                host.manufacturer = health.manufacturer;
                host.model = health.model;
                host.phoneNumber = health.phoneNumber;
                if (health.battery != null) {
                    int percent = health.battery.optInt("percent", -1);
                    if (percent >= 0 && percent <= 100) {
                        host.batteryPercent = percent;
                        host.batteryCharging = health.battery.optBoolean("charging", false);
                        host.batteryAt = health.battery.optLong("observed_at_ms", 0);
                    }
                }
                host.lastSeen = System.currentTimeMillis();
                host.lastError = "";
            }
            write(values);
        }
    }

    /** User edit from the devices page: remark name and/or address.
     *  Pairing secret and agent id are untouched. */
    public void updateHost(String agentId, String customName, String host,
                           int controlPort, int pcmPort) {
        if (agentId == null) return;
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            for (RemoteHost value : values) {
                if (!value.agentId.equals(agentId)) continue;
                value.customName = customName == null ? "" : customName.trim();
                if (host != null && !host.isBlank()) value.host = host.trim();
                if (controlPort > 0 && controlPort <= 65_535) value.controlPort = controlPort;
                if (pcmPort > 0 && pcmPort <= 65_535) value.pcmPort = pcmPort;
            }
            write(values);
        }
    }

    public void markSeen(String agentId) {
        updateError(agentId, "");
    }

    /** Records a successful health probe so the UI can show the cached
     *  online state on the next process start (iOS-style) while the
     *  first probe of the new process is still running. */
    public void markOnline(String agentId, String transport) {
        if (agentId == null || agentId.isBlank()) return;
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            for (RemoteHost host : values) {
                if (!host.agentId.equals(agentId)) continue;
                host.lastOnlineAt = System.currentTimeMillis();
                host.lastTransport = "relay".equals(transport) ? "relay" : "lan";
            }
            write(values);
        }
    }

    public void markError(String agentId, String error) {
        updateError(agentId, error == null ? "" : error);
    }

    private void updateError(String agentId, String error) {
        if (agentId == null || agentId.isBlank()) return;
        synchronized (LOCK) {
            List<RemoteHost> values = hosts();
            for (RemoteHost host : values) {
                if (!host.agentId.equals(agentId)) continue;
                host.lastError = error == null ? "" : error;
                if (error == null || error.isEmpty()) host.lastSeen = System.currentTimeMillis();
            }
            write(values);
        }
    }

    private void write(List<RemoteHost> values) {
        JSONArray encoded = new JSONArray();
        try {
            for (RemoteHost host : values) encoded.put(host.toJson());
        } catch (Exception ignored) {
            return;
        }
        preferences.edit().putString(HOSTS, encoded.toString()).apply();
    }
}
