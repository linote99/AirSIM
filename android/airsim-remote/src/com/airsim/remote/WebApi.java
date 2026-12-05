package com.airsim.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Plain-HTTP client for the gateway's web-phone server (:8880).
 *  The signed VoWLAN control channel (:8581, AirSIMApi) does NOT serve
 *  these paths, so contacts / call log / blocking go here instead.
 *  Every call runs on a background thread; all of them throw on failure
 *  so the caller can tell "not our gateway" from "unreachable". */
public final class WebApi {
    public enum Gateway { OURS, NOT_OURS, UNREACHABLE }

    private static final int TIMEOUT_MS = 8_000;
    private static final int WEB_PORT = 8880;

    private WebApi() {}

    /** Detects whether the paired host runs the Lino 通话网关 plugin:
     *  ours answers GET /api/contacts with a contacts array; any other
     *  gateway answers 404 (or another HTTP error); a refused/timeout
     *  connection is UNREACHABLE (host down or not on this network). */
    public static Gateway checkGateway(RemoteHost host) {
        try {
            JSONObject body = get(host, "/api/contacts");
            return body.has("contacts") ? Gateway.OURS : Gateway.NOT_OURS;
        } catch (HttpStatus error) {
            return Gateway.NOT_OURS;
        } catch (Exception error) {
            return Gateway.UNREACHABLE;
        }
    }

    /** Contacts from the gateway (the same store the web phone uses). */
    public static List<JSONObject> contacts(RemoteHost host) throws Exception {
        JSONObject body = get(host, "/api/contacts");
        JSONArray array = body.optJSONArray("contacts");
        List<JSONObject> list = new ArrayList<>();
        if (array == null) return list;
        for (int index = 0; index < array.length(); index++) {
            JSONObject contact = array.optJSONObject(index);
            if (contact != null) list.add(contact);
        }
        return list;
    }

    public static void addContact(RemoteHost host, String name, String number) throws Exception {
        post(host, "/api/contacts",
                new JSONObject().put("name", name).put("number", number));
    }

    /** With an empty number the whole contact is deleted. */
    public static void deleteContact(RemoteHost host, String name, String number) throws Exception {
        post(host, "/api/contacts/delete",
                new JSONObject().put("name", name).put("number", number));
    }

    /** Adds a number to the block list; returns {ok, added, already, turned_on}. */
    public static JSONObject blockAdd(RemoteHost host, String number) throws Exception {
        return post(host, "/api/block/add", new JSONObject().put("number", number));
    }

    /** Clears the gateway's call log (the web phone's history). */
    public static void clearCalls(RemoteHost host) throws Exception {
        post(host, "/api/calls/clear", new JSONObject());
    }

    /** Deletes one entry from the gateway's call log (the web phone's history). */
    public static void deleteCall(RemoteHost host, long time, String number) throws Exception {
        post(host, "/api/calls/delete",
                new JSONObject().put("t", time).put("num", number));
    }

    /** The gateway's call log (/api/calls), mapped to the app's record
     *  shape so it merges with the local AirSIM history. */
    public static List<JSONObject> gatewayCalls(RemoteHost host) throws Exception {
        JSONObject body = get(host, "/api/calls");
        JSONArray array = body.optJSONArray("calls");
        List<JSONObject> list = new ArrayList<>();
        if (array == null) return list;
        for (int index = 0; index < array.length(); index++) {
            JSONObject entry = array.optJSONObject(index);
            if (entry == null) continue;
            long time = entry.optLong("t", 0);
            String number = entry.optString("num", "");
            if (time <= 0 || number.isEmpty()) continue;
            String direction = entry.optString("dir", "out");
            String result = entry.optString("res", "");
            long duration = Math.max(0, entry.optLong("dur", 0));
            JSONObject record = new JSONObject()
                    .put("id", "gw-" + time + "-" + number)
                    .put("gw_t", time)
                    .put("direction", "in".equals(direction) ? "incoming" : "outgoing")
                    .put("number", number)
                    .put("missed", "missed".equals(result) || "voicemail".equals(result))
                    .put("state", result)
                    .put("started_at", Instant.ofEpochSecond(time).toString())
                    .put("ended_at", Instant.ofEpochSecond(time + duration).toString())
                    .put("updated_at", Instant.ofEpochSecond(time).toString());
            list.add(record);
        }
        return list;
    }

    private static JSONObject get(RemoteHost host, String path) throws Exception {
        return new JSONObject(request(host, "GET", path, null));
    }

    private static JSONObject post(RemoteHost host, String path, JSONObject payload)
            throws Exception {
        return new JSONObject(request(host, "POST", path, payload.toString()));
    }

    private static String request(RemoteHost host, String method, String path, String body)
            throws Exception {
        URL url = new URL("http://" + host.host + ":" + WEB_PORT + path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json");
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = connection.getResponseCode();
        InputStream in = status >= 200 && status < 300
                ? connection.getInputStream() : connection.getErrorStream();
        String text = in == null ? "" : readFully(in);
        connection.disconnect();
        if (status < 200 || status >= 300) throw new HttpStatus(status);
        return text;
    }

    private static String readFully(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static final class HttpStatus extends Exception {
        final int status;

        HttpStatus(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }
}
