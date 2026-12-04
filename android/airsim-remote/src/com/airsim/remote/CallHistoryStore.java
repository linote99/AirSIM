package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Local call log; the host's history is an event source, not the UI source of truth. */
public final class CallHistoryStore {
    private static final String FILE = "airsim_remote_calls";
    private static final String RECORDS = "records";
    private static final int MAX_RECORDS = 100;
    private static final Object LOCK = new Object();

    private final SharedPreferences preferences;

    public CallHistoryStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public void observe(JSONObject snapshot) {
        if (snapshot == null) return;
        synchronized (LOCK) {
            List<JSONObject> records = read();
            JSONObject active = snapshot.optJSONObject("active");
            if (active != null && !"ended".equals(active.optString("state"))) {
                merge(records, active);
            }
            JSONArray history = snapshot.optJSONArray("history");
            if (history != null) {
                for (int index = 0; index < history.length(); index++) {
                    JSONObject item = history.optJSONObject(index);
                    if (item != null) merge(records, item);
                }
            }
            records.sort(Comparator.comparingLong(CallHistoryStore::sortTime).reversed());
            while (records.size() > MAX_RECORDS) records.remove(records.size() - 1);
            write(records);
        }
    }

    public void addEnded(RemoteState.ActiveCall call) {
        if (call == null) return;
        synchronized (LOCK) {
            List<JSONObject> records = read();
            try {
                merge(records, new JSONObject()
                        .put("id", call.id)
                        .put("android_id", call.androidId)
                        .put("direction", call.direction)
                        .put("state", "ended")
                        .put("number", call.number)
                        .put("missed", call.missed)
                        .put("slot_index", call.slotIndex)
                        .put("ended_at", Instant.now().toString()));
            } catch (Exception ignored) {
                return;
            }
            records.sort(Comparator.comparingLong(CallHistoryStore::sortTime).reversed());
            while (records.size() > MAX_RECORDS) records.remove(records.size() - 1);
            write(records);
        }
    }

    public List<JSONObject> recent() {
        synchronized (LOCK) {
            return read();
        }
    }

    public void clear() {
        synchronized (LOCK) {
            preferences.edit().remove(RECORDS).apply();
        }
    }

    private static void merge(List<JSONObject> records, JSONObject incoming) {
        String id = incoming.optString("id", "");
        if (id.isEmpty()) return;
        for (int index = 0; index < records.size(); index++) {
            JSONObject existing = records.get(index);
            if (!id.equals(existing.optString("id"))) continue;
            try {
                // Never let a stale active snapshot overwrite a terminal record.
                if ("ended".equals(existing.optString("state"))
                        && !"ended".equals(incoming.optString("state"))) return;
                for (String key : new String[]{"android_id", "direction", "state", "number",
                        "missed", "slot_index", "started_at", "ended_at", "updated_at"}) {
                    if (incoming.has(key)) existing.put(key, incoming.opt(key));
                }
            } catch (Exception ignored) {}
            return;
        }
        try {
            records.add(new JSONObject(incoming.toString()));
        } catch (Exception ignored) {}
    }

    private static long sortTime(JSONObject record) {
        String value = record.optString("ended_at", record.optString("updated_at",
                record.optString("started_at", "")));
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private List<JSONObject> read() {
        List<JSONObject> records = new ArrayList<>();
        try {
            JSONArray encoded = new JSONArray(preferences.getString(RECORDS, "[]"));
            for (int index = 0; index < encoded.length(); index++) {
                JSONObject value = encoded.optJSONObject(index);
                if (value != null) records.add(value);
            }
        } catch (Exception ignored) {}
        return records;
    }

    private void write(List<JSONObject> records) {
        JSONArray encoded = new JSONArray();
        for (JSONObject record : records) encoded.put(record);
        preferences.edit().putString(RECORDS, encoded.toString()).apply();
    }
}
