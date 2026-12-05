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
    private static final String CLEARED_AT = "cleared_at";
    private static final String DELETED_IDS = "deleted_ids";
    private static final int MAX_RECORDS = 100;
    private static final int MAX_DELETED_IDS = 200;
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
                if (!stale(active) && !isDeleted(active.optString("id", ""))) merge(records, active);
            }
            JSONArray history = snapshot.optJSONArray("history");
            if (history != null) {
                for (int index = 0; index < history.length(); index++) {
                    JSONObject item = history.optJSONObject(index);
                    if (item != null && !stale(item)
                            && !isDeleted(item.optString("id", ""))) merge(records, item);
                }
            }
            records.sort(Comparator.comparingLong(CallHistoryStore::sortTime).reversed());
            while (records.size() > MAX_RECORDS) records.remove(records.size() - 1);
            write(records);
        }
    }

    public void addEnded(RemoteState.ActiveCall call) {
        if (call == null) return;
        if (isDeleted(call.id)) return;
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
            // Remember when the user cleared, so the gateway's next history
            // snapshot cannot resurrect the deleted records (observe() merges
            // it back). New calls carry a later timestamp and still merge.
            // The per-record deleted set is covered by the watermark now.
            preferences.edit().remove(RECORDS)
                    .remove(DELETED_IDS)
                    .putLong(CLEARED_AT, System.currentTimeMillis()).apply();
        }
    }

    /** When the user last cleared (epoch ms, 0 = never). */
    public long clearedAt() {
        return preferences.getLong(CLEARED_AT, 0);
    }

    /** Deletes one record by its gateway call id; no-op when unknown.
     *  The id is remembered so the next history snapshot cannot bring
     *  the record back (observe() merges the snapshot in). */
    public void remove(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (LOCK) {
            List<JSONObject> records = read();
            for (int index = 0; index < records.size(); index++) {
                if (id.equals(records.get(index).optString("id"))) {
                    records.remove(index);
                    write(records);
                    break;
                }
            }
            markDeleted(id);
        }
    }

    /** Remembers a deleted record id so observe() skips it. */
    private void markDeleted(String id) {
        List<String> deleted = deletedIds();
        deleted.remove(id);
        deleted.add(0, id);
        while (deleted.size() > MAX_DELETED_IDS) deleted.remove(deleted.size() - 1);
        JSONArray encoded = new JSONArray();
        for (String value : deleted) encoded.put(value);
        preferences.edit().putString(DELETED_IDS, encoded.toString()).apply();
    }

    private List<String> deletedIds() {
        List<String> result = new ArrayList<>();
        try {
            JSONArray encoded = new JSONArray(preferences.getString(DELETED_IDS, "[]"));
            for (int index = 0; index < encoded.length(); index++) {
                String value = encoded.optString(index, "");
                if (!value.isEmpty()) result.add(value);
            }
        } catch (Exception ignored) {}
        return result;
    }

    private boolean isDeleted(String id) {
        if (id == null || id.isEmpty()) return false;
        return deletedIds().contains(id);
    }

    /** True when the record predates the user's last clear (unknown time = keep). */
    private boolean stale(JSONObject item) {
        long clearedAt = preferences.getLong(CLEARED_AT, 0);
        if (clearedAt <= 0) return false;
        long time = sortTime(item);
        return time > 0 && time <= clearedAt;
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
