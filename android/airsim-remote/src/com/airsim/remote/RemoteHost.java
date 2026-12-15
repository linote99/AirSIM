package com.airsim.remote;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Pure paired-host record, deliberately independent of Android storage. */
public final class RemoteHost {
    public String agentId;
    public String name;
    /** User-set remark name; wins over the gateway-reported name and
     *  is never overwritten by health probes. Empty = use name. */
    public String customName;
    public String manufacturer;
    public String model;
    public String phoneNumber;
    public String host;
    public int controlPort;
    public int pcmPort;
    public String secret;
    public String relayUrl;
    public String relayDeviceId;
    public String relayDeviceSecret;
    public String connectionMode = "auto";
    public long clockOffsetSeconds;
    public long lastSeen;
    public String lastError;
    /** Gateway battery sample: -1 = unknown, otherwise 0-100. */
    public int batteryPercent = -1;
    public boolean batteryCharging;
    public long batteryAt;
    /** Last successful health probe (epoch ms); 0 = never. */
    public long lastOnlineAt;
    /** Transport of the last successful probe: "lan" or "relay". */
    public String lastTransport = "lan";
    /** A cached online state is shown on launch only while it is this fresh
     *  (same 5-minute window the iOS app uses for its stored health). */
    public static final long LAST_ONLINE_FRESH_MS = 300_000;

    /** True when the last successful probe is recent enough to stand in
     *  for the live state while the first probe of a new process runs. */
    public boolean lastOnlineFresh() {
        if (lastOnlineAt <= 0) return false;
        long age = System.currentTimeMillis() - lastOnlineAt;
        return age >= 0 && age < LAST_ONLINE_FRESH_MS;
    }

    public RemoteHost(String agentId, String host, int controlPort, int pcmPort, String secret) {
        this.agentId = agentId;
        this.name = "Android 设备";
        this.host = host;
        this.controlPort = controlPort;
        this.pcmPort = pcmPort;
        this.secret = secret;
    }

    public String displayName() {
        if (customName != null && !customName.isBlank()) return customName;
        if (name != null && !name.isBlank()) return name;
        if (model != null && !model.isBlank()) return model;
        return "Android 设备";
    }

    public String modelLine() {
        List<String> parts = new ArrayList<>();
        if (manufacturer != null && !manufacturer.isBlank()) parts.add(manufacturer);
        if (model != null && !model.isBlank()) parts.add(model);
        return String.join(" · ", parts);
    }

    /** SIM number line for the devices/calls pages; "未识别号码" when the
     *  gateway has not reported one (shown, not hidden). */
    public String phoneLine() {
        if (phoneNumber == null || phoneNumber.isBlank()) return "未识别号码";
        return phoneNumber.trim();
    }

    public String addressLine() {
        return host + ":" + controlPort + " / PCM " + pcmPort;
    }

    /** Battery line for the devices page, or null when the gateway gave no sample. */
    public String batteryLine() {
        if (batteryPercent < 0 || batteryPercent > 100) return null;
        return batteryCharging
                ? "电量 " + batteryPercent + "% · 充电中"
                : "电量 " + batteryPercent + "%";
    }

    /** "88%" / "88% · 充电中", or null when unknown — the caption that
     *  sits next to the battery icon in the header and on the devices
     *  page (no “电量” prefix: the icon says it). */
    public String batteryPercentText() {
        if (batteryPercent < 0 || batteryPercent > 100) return null;
        return batteryCharging ? batteryPercent + "% · 充电中" : batteryPercent + "%";
    }

    public byte[] secretBytes() {
        try {
            return Base64.getUrlDecoder().decode(secret);
        } catch (IllegalArgumentException invalid) {
            return new byte[0];
        }
    }

    public boolean usable() {
        return agentId != null && !agentId.isBlank()
                && host != null && !host.isBlank()
                && controlPort > 0 && controlPort <= 65_535
                && pcmPort > 0 && pcmPort <= 65_535
                && secretBytes().length == 32;
    }

    public boolean hasRelay() {
        return relayUrl != null && relayUrl.startsWith("https://")
                && relayDeviceId != null && !relayDeviceId.isBlank()
                && relayDeviceSecret != null && relayDeviceSecret.length() >= 16;
    }

    public boolean relayPreferred() {
        return "relay".equals(connectionMode);
    }

    public boolean lanPreferred() {
        return "lan".equals(connectionMode);
    }

    public JSONObject toJson() throws Exception {
        return new JSONObject()
                .put("agent_id", agentId)
                .put("name", name == null ? "" : name)
                .put("custom_name", customName == null ? "" : customName)
                .put("manufacturer", manufacturer == null ? "" : manufacturer)
                .put("model", model == null ? "" : model)
                .put("phone_number", phoneNumber == null ? "" : phoneNumber)
                .put("host", host)
                .put("control_port", controlPort)
                .put("pcm_port", pcmPort)
                .put("secret", secret)
                .put("relay_url", relayUrl == null ? "" : relayUrl)
                .put("relay_device_id", relayDeviceId == null ? "" : relayDeviceId)
                .put("relay_device_secret", relayDeviceSecret == null ? "" : relayDeviceSecret)
                .put("connection_mode", connectionMode == null ? "auto" : connectionMode)
                .put("clock_offset_s", clockOffsetSeconds)
                .put("last_seen", lastSeen)
                .put("battery_percent", batteryPercent)
                .put("battery_charging", batteryCharging)
                .put("battery_at", batteryAt)
                .put("last_online_at", lastOnlineAt)
                .put("last_transport", lastTransport == null ? "lan" : lastTransport)
                .put("last_error", lastError == null ? "" : lastError);
    }

    public static RemoteHost fromJson(JSONObject value) {
        RemoteHost result = new RemoteHost(value.optString("agent_id"), value.optString("host"),
                value.optInt("control_port"), value.optInt("pcm_port"),
                value.optString("secret"));
        result.name = value.optString("name", "");
        result.customName = value.optString("custom_name", "");
        result.manufacturer = value.optString("manufacturer", "");
        result.model = value.optString("model", "");
        result.phoneNumber = value.optString("phone_number", "");
        result.relayUrl = value.optString("relay_url", "");
        result.relayDeviceId = value.optString("relay_device_id", "");
        result.relayDeviceSecret = value.optString("relay_device_secret", "");
        result.connectionMode = value.optString("connection_mode", "auto");
        result.clockOffsetSeconds = value.optLong("clock_offset_s", 0);
        result.lastSeen = value.optLong("last_seen", 0);
        result.batteryPercent = value.optInt("battery_percent", -1);
        result.batteryCharging = value.optBoolean("battery_charging", false);
        result.batteryAt = value.optLong("battery_at", 0);
        result.lastOnlineAt = value.optLong("last_online_at", 0);
        result.lastTransport = value.optString("last_transport", "lan");
        result.lastError = value.optString("last_error", "");
        return result;
    }
}
