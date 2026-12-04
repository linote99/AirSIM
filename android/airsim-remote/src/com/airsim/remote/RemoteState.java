package com.airsim.remote;

import org.json.JSONArray;
import org.json.JSONObject;

/** Process-wide snapshot shared by the polling service and the UI. */
public final class RemoteState {
    public enum Connection { UNPAIRED, CONNECTING, ONLINE, OFFLINE }

    public static volatile Connection connection = Connection.UNPAIRED;
    public static volatile String detail = "尚未配对";
    public static volatile String hostName = "";
    public static volatile String hostModel = "";
    public static volatile JSONArray simSlots = new JSONArray();
    public static volatile ActiveCall active;
    public static volatile long revision;
    public static volatile long updatedAt;
    public static volatile String hostId = "";
    public static volatile String lastError = "";
    public static volatile String transport = "";

    private RemoteState() {}

    public static final class ActiveCall {
        public final String id;
        public final String androidId;
        public final String direction;
        public final String state;
        public final String number;
        public final boolean missed;
        public final int slotIndex;
        public final boolean relay;
        public final String callUuid;
        public final long generation;
        public final String callSecret;
        public final String mediaUrl;
        public final String agentId;

        ActiveCall(String id, String androidId, String direction, String state,
                   String number, boolean missed, int slotIndex) {
            this(id, androidId, direction, state, number, missed, slotIndex,
                    false, "", 1, "", "", "");
        }

        ActiveCall(String id, String androidId, String direction, String state,
                   String number, boolean missed, int slotIndex, boolean relay,
                   String callUuid, long generation, String callSecret,
                   String mediaUrl, String agentId) {
            this.id = id == null ? "" : id;
            this.androidId = androidId == null ? "" : androidId;
            this.direction = direction == null ? "" : direction;
            this.state = state == null ? "" : state;
            this.number = number == null ? "" : number;
            this.missed = missed;
            this.slotIndex = slotIndex;
            this.relay = relay;
            this.callUuid = callUuid == null ? "" : callUuid;
            this.generation = Math.max(1, generation);
            this.callSecret = callSecret == null ? "" : callSecret;
            this.mediaUrl = mediaUrl == null ? "" : mediaUrl;
            this.agentId = agentId == null ? "" : agentId;
        }

        public boolean ringing() {
            return "incoming".equals(direction)
                    && ("incoming".equals(state) || "ringing".equals(state));
        }

        public boolean active() {
            return "active".equals(state) || "held".equals(state);
        }

        public boolean dialing() {
            return "dialing".equals(state);
        }

        public boolean terminal() {
            return "ended".equals(state) || "failed".equals(state);
        }

        public String title() {
            if (number != null && !number.isBlank()) return number;
            return ringing() ? "未知来电" : "未知号码";
        }
    }

    public static void setConnecting(String text) {
        connection = Connection.CONNECTING;
        detail = text == null ? "" : text;
        updatedAt = System.currentTimeMillis();
    }

    public static void setOnline(RemoteHost host, String text) {
        if (host != null) {
            hostId = host.agentId;
            hostName = host.displayName();
            hostModel = host.modelLine();
        }
        connection = Connection.ONLINE;
        transport = "lan";
        detail = text == null ? "在线" : text;
        lastError = "";
        updatedAt = System.currentTimeMillis();
    }

    public static void setRelayOnline(RemoteHost host, String text) {
        if (host != null) {
            hostId = host.agentId;
            hostName = host.displayName();
            hostModel = host.modelLine();
        }
        connection = Connection.ONLINE;
        transport = "relay";
        detail = text == null ? "Relay 在线" : text;
        lastError = "";
        updatedAt = System.currentTimeMillis();
    }

    public static void setOffline(String error) {
        connection = Connection.OFFLINE;
        detail = "连接中断";
        lastError = error == null ? "" : error;
        updatedAt = System.currentTimeMillis();
    }

    public static void publishRelayIncoming(RelayApi.RelayCall call, String state,
                                            boolean missed) {
        if (call == null) return;
        active = new ActiveCall(call.callId, call.callUuid, "incoming", state,
                call.number, missed, -1, true, call.callUuid, call.generation,
                call.callSecret, call.mediaUrl, call.agentId);
        transport = "relay";
        updatedAt = System.currentTimeMillis();
    }

    public static void publishRelayOutgoing(RelayApi.RelayCall call, String state) {
        if (call == null) return;
        active = new ActiveCall(call.callId, call.callUuid, "outgoing", state,
                call.number, false, -1, true, call.callUuid, call.generation,
                call.callSecret, call.mediaUrl, call.agentId);
        transport = "relay";
        updatedAt = System.currentTimeMillis();
    }

    public static void publishRelayState(String callUuid, String state) {
        ActiveCall current = active;
        if (current == null || !current.relay || !callUuid.equals(current.callUuid)) return;
        if ("ended".equals(state) || "failed".equals(state)) {
            active = null;
        } else {
            active = new ActiveCall(current.id, current.androidId, current.direction,
                    state, current.number, current.missed, current.slotIndex, true,
                    current.callUuid, current.generation, current.callSecret,
                    current.mediaUrl, current.agentId);
        }
        updatedAt = System.currentTimeMillis();
    }

    public static void clearRelayCall() {
        if (active != null && active.relay) active = null;
    }

    public static void setUnpaired() {
        connection = Connection.UNPAIRED;
        detail = "尚未配对";
        hostId = "";
        hostName = "";
        hostModel = "";
        active = null;
        simSlots = new JSONArray();
        transport = "";
        lastError = "";
        updatedAt = System.currentTimeMillis();
    }

    public static void publish(JSONObject snapshot) throws Exception {
        revision = snapshot.optLong("revision", revision);
        JSONObject raw = snapshot.optJSONObject("active");
        if (raw == null || "ended".equals(raw.optString("state"))) {
            active = null;
        } else {
            active = new ActiveCall(raw.optString("id"), raw.optString("android_id"),
                    raw.optString("direction"), raw.optString("state"),
                    raw.optString("number"), raw.optBoolean("missed", false),
                    raw.optInt("slot_index", -1));
        }
        updatedAt = System.currentTimeMillis();
    }

    public static void publishHealth(AirSIMApi.Health health) {
        if (health == null) return;
        hostName = health.deviceName == null || health.deviceName.isBlank()
                ? hostName : health.deviceName;
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (health.manufacturer != null && !health.manufacturer.isBlank()) {
            parts.add(health.manufacturer);
        }
        if (health.model != null && !health.model.isBlank()) parts.add(health.model);
        hostModel = String.join(" · ", parts);
        if (health.simSlots != null) simSlots = health.simSlots;
    }
}
