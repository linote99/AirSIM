package com.airsim.remote;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Dual-SIM picker data, from the paired device's /v1/health sim_slots
 *  (upstream AirSIM protocol: id/label/number/default). The picker only
 *  shows when the device reports more than one slot; single-SIM devices
 *  keep the old behaviour (no sim_account is sent). The user's choice is
 *  remembered per paired host and falls back to the device's default
 *  slot when the saved choice is gone. No gateway change is needed: the
 *  client only sends sim_account, the device decides what it means. */
public final class SimSlots {
    private static final String PREFS = "airsim_sim";

    public static final class Slot {
        public final String id;
        public final String label;
        public final String number;
        public final boolean isDefault;

        Slot(String id, String label, String number, boolean isDefault) {
            this.id = id == null ? "" : id;
            this.label = label == null || label.isBlank() ? "SIM" : label;
            this.number = number == null ? "" : number;
            this.isDefault = isDefault;
        }
    }

    private SimSlots() {}

    /** Slots from the last health poll; empty when unknown or single-SIM. */
    public static List<Slot> available() {
        List<Slot> slots = new ArrayList<>();
        JSONArray raw = RemoteState.simSlots;
        if (raw == null) return slots;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "");
            if (id.isEmpty()) id = String.valueOf(i);
            slots.add(new Slot(id,
                    item.optString("label", "SIM " + (i + 1)),
                    item.optString("number", ""),
                    item.optBoolean("default", i == 0)));
        }
        return slots;
    }

    /** True when the picker should be shown (more than one slot). */
    public static boolean hasChoice() {
        return available().size() > 1;
    }

    /** The slot id to use for this host: the saved choice when it still
     *  exists, else the device's default slot, else "" (let the device
     *  decide). Never null. */
    public static String selectedSim(Context context, String agentId) {
        List<Slot> slots = available();
        if (slots.size() <= 1) return "";
        String saved = "";
        if (context != null && agentId != null) {
            saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(agentId, "");
        }
        for (Slot slot : slots) {
            if (slot.id.equals(saved)) return saved;
        }
        for (Slot slot : slots) {
            if (slot.isDefault) return slot.id;
        }
        return slots.get(0).id;
    }

    public static void setSelectedSim(Context context, String agentId, String id) {
        if (context == null || agentId == null || id == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(agentId, id).apply();
    }
}
