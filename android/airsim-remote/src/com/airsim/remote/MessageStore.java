package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Local SMS history for the remote client. */
public final class MessageStore {
    private static final String FILE = "airsim_remote_messages";
    private static final String RECORDS = "records";
    private static final String DELETED_THREADS = "deleted_threads";
    private static final int MAX_RECORDS = 2_000;
    private static final Object LOCK = new Object();

    private final SharedPreferences preferences;

    public MessageStore(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static final class ThreadSummary {
        public final String peer;
        public final String lastText;
        public final String timestamp;
        public final int unread;
        public final boolean outgoing;

        ThreadSummary(String peer, String lastText, String timestamp, int unread, boolean outgoing) {
            this.peer = peer;
            this.lastText = lastText;
            this.timestamp = timestamp;
            this.unread = unread;
            this.outgoing = outgoing;
        }
    }

    public List<JSONObject> mergeIncoming(JSONArray messages) {
        List<JSONObject> added = new ArrayList<>();
        if (messages == null) return added;
        synchronized (LOCK) {
            List<JSONObject> records = read();
            for (int index = 0; index < messages.length(); index++) {
                JSONObject value = messages.optJSONObject(index);
                if (value == null) continue;
                String id = value.optString("delivery_id", "");
                if (id.isEmpty() || contains(records, id)) continue;
                String peer = value.optString("sender", "未知号码");
                // Skip messages that predate the user's deletion of this
                // thread, so the next sync cannot resurrect it.
                long deleted = deletedAt(peer);
                if (deleted > 0) {
                    long time = parseTime(value.optString("timestamp", ""));
                    if (time > 0 && time <= deleted) continue;
                }
                try {
                    JSONObject record = new JSONObject()
                            .put("id", id)
                            .put("peer", value.optString("sender", "未知号码"))
                            .put("body", value.optString("content", ""))
                            .put("timestamp", value.optString("timestamp",
                                    Instant.now().toString()))
                            .put("sim_slot", value.optString("sim_slot", ""))
                            .put("outgoing", false)
                            .put("unread", true);
                    records.add(record);
                    added.add(new JSONObject(record.toString()));
                } catch (Exception ignored) {}
            }
            trimAndWrite(records);
        }
        return added;
    }

    public JSONObject addOutgoing(String peer, String body) {
        synchronized (LOCK) {
            List<JSONObject> records = read();
            try {
                JSONObject record = new JSONObject()
                        .put("id", "local-" + UUID.randomUUID())
                        .put("peer", peer)
                        .put("body", body)
                        .put("timestamp", Instant.now().toString())
                        .put("sim_slot", "")
                        .put("outgoing", true)
                        .put("unread", false);
                records.add(record);
                trimAndWrite(records);
                return new JSONObject(record.toString());
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    public List<ThreadSummary> threads() {
        synchronized (LOCK) {
            Map<String, ThreadSummary> groups = new LinkedHashMap<>();
            List<JSONObject> records = read();
            records.sort(Comparator.comparing(item -> item.optString("timestamp", "")));
            for (JSONObject record : records) {
                String peer = record.optString("peer", "未知号码");
                ThreadSummary previous = groups.get(peer);
                int unread = (previous == null ? 0 : previous.unread)
                        + (record.optBoolean("unread", false) ? 1 : 0);
                groups.put(peer, new ThreadSummary(peer, record.optString("body", ""),
                        record.optString("timestamp", ""), unread,
                        record.optBoolean("outgoing", false)));
            }
            List<ThreadSummary> result = new ArrayList<>(groups.values());
            result.sort(Comparator.comparing((ThreadSummary item) -> item.timestamp).reversed());
            return result;
        }
    }

    public List<JSONObject> messages(String peer) {
        List<JSONObject> result = new ArrayList<>();
        synchronized (LOCK) {
            for (JSONObject record : read()) {
                if (peer.equals(record.optString("peer"))) result.add(record);
            }
        }
        result.sort(Comparator.comparing(item -> item.optString("timestamp", "")));
        return result;
    }

    public void markRead(String peer) {
        synchronized (LOCK) {
            List<JSONObject> records = read();
            boolean changed = false;
            for (JSONObject record : records) {
                if (peer.equals(record.optString("peer")) && record.optBoolean("unread", false)) {
                    try {
                        record.put("unread", false);
                        changed = true;
                    } catch (Exception ignored) {}
                }
            }
            if (changed) write(records);
        }
    }

    public int unreadCount() {
        synchronized (LOCK) {
            int count = 0;
            for (JSONObject record : read()) if (record.optBoolean("unread", false)) count++;
            return count;
        }
    }

    public void clear() {
        synchronized (LOCK) {
            preferences.edit().remove(RECORDS).apply();
        }
    }

    /** Deletes a whole thread (all messages with this peer) and remembers
     *  the deletion time, so the gateway sync cannot bring it back. */
    public void deleteThread(String peer) {
        if (peer == null || peer.isEmpty()) return;
        synchronized (LOCK) {
            List<JSONObject> records = read();
            records.removeIf(record -> peer.equals(record.optString("peer")));
            write(records);
            try {
                JSONObject deleted = new JSONObject(preferences.getString(DELETED_THREADS, "{}"));
                deleted.put(peer, System.currentTimeMillis());
                preferences.edit().putString(DELETED_THREADS, deleted.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    private long deletedAt(String peer) {
        try {
            return new JSONObject(preferences.getString(DELETED_THREADS, "{}"))
                    .optLong(peer, 0);
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static long parseTime(String iso) {
        if (iso == null || iso.isEmpty()) return 0;
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static boolean contains(List<JSONObject> records, String id) {
        for (JSONObject record : records) if (id.equals(record.optString("id"))) return true;
        return false;
    }

    private void trimAndWrite(List<JSONObject> records) {
        while (records.size() > MAX_RECORDS) records.remove(0);
        write(records);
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
