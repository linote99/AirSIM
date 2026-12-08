package com.airsim.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Authenticated VoWLAN client for one paired Android AirSIM host. */
public final class AirSIMApi {
    private static final int MAX_RESPONSE = 1_048_576;
    private final RemoteHost host;
    private final byte[] secret;

    public AirSIMApi(RemoteHost host) {
        this.host = host;
        this.secret = host.secretBytes();
        if (secret.length != 32) throw new IllegalArgumentException("paired secret is invalid");
    }

    public static final class ApiException extends IOException {
        public final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public static final class Health {
        public String agentId;
        public String deviceName;
        public String manufacturer;
        public String model;
        public String phoneNumber;
        public JSONArray simSlots;
        public JSONObject battery;
    }

    public static final class DialReceipt {
        public String androidId;
        public String backendId;
    }

    private static final class Response {
        final int status;
        final String body;
        final String nonce;
        final String method;
        final String path;

        Response(int status, String body, String nonce, String method, String path) {
            this.status = status;
            this.body = body;
            this.nonce = nonce;
            this.method = method;
            this.path = path;
        }
    }

    public Health health() throws Exception {
        Response response = signed("GET", "/v1/health", new byte[0], 8_000);
        JSONObject body = object(response);
        String agentId = body.optString("agent_id", "");
        String proof = body.optString("identity_proof", "");
        if (agentId.isEmpty() || proof.isEmpty()
                || !VoWLANAuth.verify(secret, proof,
                "AIRSIM-HEALTH1\n" + response.nonce + "\n" + agentId)) {
            throw new ApiException(401, "安卓身份证明无效");
        }
        if (!agentId.equals(host.agentId)) {
            throw new ApiException(409, "配对的安卓身份已变化，请删除后重新配对");
        }
        Health health = new Health();
        health.agentId = agentId;
        health.deviceName = body.optString("device_name", "");
        health.manufacturer = body.optString("manufacturer", "");
        health.model = body.optString("model", "");
        health.phoneNumber = body.optString("phone_number", "");
        health.simSlots = body.optJSONArray("sim_slots");
        health.battery = body.optJSONObject("battery");
        return health;
    }

    public JSONObject status() throws Exception {
        return object(signed("GET", "/api/calls/status", new byte[0], 8_000));
    }

    public JSONObject events(long after, int timeoutMillis) throws Exception {
        int bounded = Math.max(1_000, Math.min(25_000, timeoutMillis));
        String path = "/api/calls/events?after=" + after + "&timeout_ms=" + bounded;
        return object(signed("GET", path, new byte[0], bounded + 5_000));
    }

    public DialReceipt dial(String number, String operationId, String simAccount)
            throws Exception {
        JSONObject payload = new JSONObject()
                .put("number", number)
                .put("operation_id", operationId);
        if (simAccount != null && !simAccount.isEmpty()) payload.put("sim_account", simAccount);
        Response response = signed("POST", "/api/calls/dial",
                payload.toString().getBytes(StandardCharsets.UTF_8), 18_000);
        JSONObject body = object(response);
        DialReceipt receipt = new DialReceipt();
        receipt.androidId = body.optString("android_id", "");
        receipt.backendId = body.optString("backend_id", "");
        String proof = body.optString("operation_proof", "");
        if (!proof.isEmpty()) {
            String canonical = "AIRSIM-DIAL1\n" + response.nonce + "\n" + operationId + "\n"
                    + receipt.androidId + "\n" + receipt.backendId;
            if (receipt.androidId.isEmpty() || receipt.backendId.isEmpty()
                    || !VoWLANAuth.verify(secret, proof, canonical)) {
                throw new ApiException(409, "拨号回执无效");
            }
        }
        return receipt;
    }

    public void answer(String callId) throws Exception {
        postCall("/api/calls/answer", callId);
    }

    public void reject(String callId) throws Exception {
        postCall("/api/calls/reject", callId);
    }

    public void hangup(String callId) throws Exception {
        postCall("/api/calls/hangup", callId);
    }

    public void dtmf(String callId, String digit) throws Exception {
        JSONObject payload = new JSONObject().put("digit", digit);
        if (callId != null && !callId.isEmpty()) payload.put("call_id", callId);
        object(signed("POST", "/api/calls/dtmf",
                payload.toString().getBytes(StandardCharsets.UTF_8), 8_000));
    }

    public void setMuted(boolean muted) throws Exception {
        JSONObject payload = new JSONObject().put("muted", muted);
        Response response = signed("POST", "/api/calls/audio/mute",
                payload.toString().getBytes(StandardCharsets.UTF_8), 5_000);
        if (response.status == 204 || response.body.isBlank()) return;
        object(response);
    }

    public JSONArray messages() throws Exception {
        Response response = signed("GET", "/api/sms", new byte[0], 8_000);
        if (response.status < 200 || response.status >= 300) {
            object(response);
            return new JSONArray();
        }
        requireBody(response);
        try {
            return new JSONArray(response.body);
        } catch (Exception error) {
            throw invalid(response, error);
        }
    }

    public JSONObject sendSms(String phone, String message) throws Exception {
        return sendSms(phone, message, "");
    }

    /** v31: simAccount is the sim_slots id from /v1/health ("" = device
     *  default). Sent as sim_account, the upstream field the device
     *  uses to pick the sending SIM. */
    public JSONObject sendSms(String phone, String message, String simAccount) throws Exception {
        JSONObject payload = new JSONObject().put("phone", phone).put("message", message);
        if (simAccount != null && !simAccount.isEmpty()) payload.put("sim_account", simAccount);
        return object(signed("POST", "/api/sms/send",
                payload.toString().getBytes(StandardCharsets.UTF_8), 80_000));
    }

    public void acknowledgeSms(JSONArray ids) throws Exception {
        if (ids == null || ids.length() == 0) return;
        JSONObject payload = new JSONObject().put("ids", ids);
        Response response = signed("POST", "/api/sms/ack",
                payload.toString().getBytes(StandardCharsets.UTF_8), 8_000);
        if (response.status == 204 || response.body.isBlank()) return;
        object(response);
    }

    private void postCall(String path, String callId) throws Exception {
        JSONObject payload = new JSONObject();
        if (callId != null && !callId.isEmpty()) payload.put("call_id", callId);
        Response response = signed("POST", path,
                payload.toString().getBytes(StandardCharsets.UTF_8), 12_000);
        if (response.status == 204 || response.body.isBlank()) return;
        object(response);
    }

    private JSONObject object(Response response) throws Exception {
        if (response.status < 200 || response.status >= 300) {
            String error = "";
            try {
                error = new JSONObject(response.body).optString("error", "");
            } catch (Exception ignored) {}
            throw new ApiException(response.status,
                    error.isEmpty() ? "安卓网关返回 HTTP " + response.status : error);
        }
        requireBody(response);
        try {
            return new JSONObject(response.body);
        } catch (Exception error) {
            throw invalid(response, error);
        }
    }

    private static void requireBody(Response response) throws ApiException {
        if (response.body == null || response.body.isBlank()) {
            throw new ApiException(response.status,
                    "安卓网关返回空响应（" + response.method + " " + response.path
                            + "，HTTP " + response.status + "）");
        }
    }

    private static ApiException invalid(Response response, Exception error) {
        return new ApiException(response.status,
                "安卓网关响应格式错误（" + response.method + " " + response.path
                        + "）：" + error.getMessage());
    }

    private Response signed(String method, String pathAndQuery, byte[] body, int timeoutMs)
            throws Exception {
        long timestamp = System.currentTimeMillis() / 1000L + host.clockOffsetSeconds;
        String nonce = nonce();
        String canonical = VoWLANAuth.canonicalRequest(method, pathAndQuery, body, timestamp, nonce);
        String signature = VoWLANAuth.sign(secret, canonical);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-AirSIM-VoWLAN-Version", "1");
        headers.put("X-AirSIM-VoWLAN-Timestamp", Long.toString(timestamp));
        headers.put("X-AirSIM-VoWLAN-Nonce", nonce);
        headers.put("X-AirSIM-VoWLAN-Signature", signature);
        return request(method, pathAndQuery, body, headers, timeoutMs, nonce);
    }

    private Response request(String method, String path, byte[] body,
                             Map<String, String> extraHeaders, int timeoutMs, String nonce)
            throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host.host, host.controlPort), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            OutputStream output = socket.getOutputStream();
            StringBuilder header = new StringBuilder()
                    .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(host.host).append(':').append(host.controlPort).append("\r\n")
                    .append("Accept: application/json\r\n")
                    .append("Content-Type: application/json\r\n")
                    .append("Content-Length: ").append(body.length).append("\r\n")
                    .append("Connection: close\r\n");
            for (Map.Entry<String, String> item : extraHeaders.entrySet()) {
                header.append(item.getKey()).append(": ").append(item.getValue()).append("\r\n");
            }
            header.append("\r\n");
            output.write(header.toString().getBytes(StandardCharsets.US_ASCII));
            output.write(body);
            output.flush();
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            String statusLine = readLine(input);
            if (statusLine == null || !statusLine.startsWith("HTTP/1.")) {
                throw new IOException("安卓网关响应无效");
            }
            String[] parts = statusLine.split(" ", 3);
            int status = parts.length >= 2 ? Integer.parseInt(parts[1]) : 0;
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
            }
            String transfer = headers.get("transfer-encoding");
            String responseBody;
            if (transfer != null && transfer.toLowerCase(Locale.ROOT).contains("chunked")) {
                responseBody = readChunked(input);
            } else {
                int length = 0;
                String encoded = headers.get("content-length");
                if (encoded != null) {
                    try {
                        length = Integer.parseInt(encoded);
                    } catch (NumberFormatException invalid) {
                        throw new IOException("安卓网关响应长度无效");
                    }
                }
                if (length < 0 || length > MAX_RESPONSE) {
                    throw new IOException("安卓网关响应过大");
                }
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] buffer = new byte[8_192];
                int remaining = length;
                while (remaining > 0) {
                    int count = input.read(buffer, 0, Math.min(buffer.length, remaining));
                    if (count < 0) throw new IOException("安卓网关响应不完整");
                    response.write(buffer, 0, count);
                    remaining -= count;
                }
                responseBody = response.toString(StandardCharsets.UTF_8.name());
            }
            return new Response(status, responseBody, nonce, method, path);
        }
    }

    private String readChunked(InputStream input) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(input);
            if (line == null) throw new IOException("安卓网关分块响应不完整");
            int semicolon = line.indexOf(';');
            String sizeText = (semicolon < 0 ? line : line.substring(0, semicolon)).trim();
            int size;
            try {
                size = Integer.parseInt(sizeText, 16);
            } catch (NumberFormatException invalid) {
                throw new IOException("安卓网关分块长度无效");
            }
            if (size < 0 || response.size() + size > MAX_RESPONSE) {
                throw new IOException("安卓网关响应过大");
            }
            if (size == 0) {
                while (true) {
                    String trailer = readLine(input);
                    if (trailer == null || trailer.isEmpty()) break;
                }
                break;
            }
            byte[] chunk = new byte[size];
            int read = 0;
            while (read < size) {
                int count = input.read(chunk, read, size - read);
                if (count < 0) throw new IOException("安卓网关分块响应不完整");
                read += count;
            }
            response.write(chunk, 0, size);
            String end = readLine(input);
            if (end == null || !end.isEmpty()) throw new IOException("安卓网关分块响应无效");
        }
        return response.toString(StandardCharsets.UTF_8.name());
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        while (line.size() < 8_192) {
            int value = input.read();
            if (value < 0) return line.size() == 0 ? null : line.toString("US-ASCII");
            if (previous == '\r' && value == '\n') {
                byte[] bytes = line.toByteArray();
                return new String(bytes, 0, Math.max(0, bytes.length - 1), StandardCharsets.US_ASCII);
            }
            line.write(value);
            previous = value;
        }
        throw new IOException("安卓网关响应头过大");
    }

    private static String nonce() {
        byte[] value = new byte[16];
        new SecureRandom().nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
