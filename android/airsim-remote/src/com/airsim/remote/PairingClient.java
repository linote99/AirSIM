package com.airsim.remote;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** One-time encrypted pairing with an AirSIM Android host. */
public final class PairingClient {
    private static final int MAX_RESPONSE = 65_536;
    private static final int TIMEOUT_MS = 10_000;

    public static final class Discovery {
        public final String host;
        public final int port;
        public final String sessionId;
        public final byte[] serverPublicKey;
        public final long expiresAtMillis;

        public Discovery(String host, int port, String sessionId, byte[] serverPublicKey,
                         long expiresAtMillis) {
            this.host = host;
            this.port = port;
            this.sessionId = sessionId;
            this.serverPublicKey = serverPublicKey;
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private static final class SessionInfo {
        String sessionId;
        byte[] serverPublicKey;
        long expiresAtMillis;
        long serverTimeMillis;
    }

    private PairingClient() {}

    public static RemoteHost pairManual(String host, int port, String code, String secret)
            throws Exception {
        SessionInfo info = fetchInfo(host, port);
        return pair(host, port, info, code, secret);
    }

    public static RemoteHost pairDiscovered(Discovery discovery, String code, String secret)
            throws Exception {
        long now = System.currentTimeMillis();
        if (discovery.expiresAtMillis > 0 && discovery.expiresAtMillis < now - 300_000L) {
            throw new IOException("配对窗口已过期，请在安卓端重新打开配对");
        }
        // Refresh the short-lived server clock and public key from the exact
        // endpoint. Bonjour TXT is public, so it must never be trusted as the
        // whole authentication material.
        SessionInfo info = fetchInfo(discovery.host, discovery.port);
        if (discovery.sessionId != null && !discovery.sessionId.isEmpty()
                && !discovery.sessionId.equals(info.sessionId)) {
            throw new IOException("配对会话已变化，请重新扫描");
        }
        return pair(discovery.host, discovery.port, info, code, secret);
    }

    private static RemoteHost pair(String host, int port, SessionInfo info,
                                       String code, String secret) throws Exception {
        if (code == null || !code.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("请输入 6 位配对码");
        }
        byte[] secretBytes = PairingCrypto.decodeBase64URL(secret);
        if (secretBytes.length != 32) throw new IllegalArgumentException("配对密钥无效");
        PairingCrypto.KeyMaterial keyMaterial = PairingCrypto.generateKeyMaterial();
        byte[] shared = PairingCrypto.sharedSecret(keyMaterial.privateRaw, info.serverPublicKey);
        byte[] key = PairingCrypto.deriveKey(shared, info.sessionId, code);
        String clientKey = PairingCrypto.base64URL(keyMaterial.publicRaw);
        JSONObject registration = new JSONObject()
                .put("cloud_enabled", false)
                .put("local_mode", true)
                .put("airsim_remote_client", true)
                .put("vowlan_secret", secret);
        byte[] sealed = PairingCrypto.seal(
                registration.toString().getBytes(StandardCharsets.UTF_8),
                key, info.sessionId);
        JSONObject claim = new JSONObject()
                .put("version", 1)
                .put("session_id", info.sessionId)
                .put("client_public_key", clientKey)
                .put("sealed_registration", PairingCrypto.base64URL(sealed))
                .put("want_direct_route", true);
        // The host may wait up to 12 seconds for its VoWLAN gateways to bind
        // before returning the signed direct-route receipt.
        Response response = request(host, port, "POST", "/pair/v1/claim",
                claim.toString().getBytes(StandardCharsets.UTF_8), 25_000);
        if (response.status != 200) {
            throw new IOException(pairingError(response.status, response.body));
        }
        if (response.body == null || response.body.isBlank()) {
            throw new IOException("配对网关返回空响应（POST /pair/v1/claim，HTTP "
                    + response.status + "）");
        }
        JSONObject body = new JSONObject(response.body);
        if (!body.optBoolean("configured", false)) {
            throw new IOException("安卓端拒绝保存配对");
        }
        String agentId = body.optString("agent_id", "");
        int controlPort = body.optInt("control_port", 0);
        int pcmPort = body.optInt("pcm_port", 0);
        String proof = body.optString("route_proof", "");
        if (agentId.isEmpty() || controlPort <= 0 || pcmPort <= 0 || proof.isEmpty()) {
            throw new IOException("安卓直连网关未就绪；请先让安卓端显示 VoWLAN 就绪后重新配对");
        }
        String canonical = "AIRSIM-DIRECT1\n" + info.sessionId + "\n" + clientKey + "\n"
                + agentId + "\n" + controlPort + "\n" + pcmPort;
        if (!VoWLANAuth.verify(secretBytes, proof, canonical)) {
            throw new IOException("直连网关身份证明无效");
        }
        RemoteHost paired = new RemoteHost(agentId, host, controlPort, pcmPort, secret);
        JSONObject relay = body.optJSONObject("relay");
        if (relay != null) {
            String relayURL = relay.optString("url", "").trim();
            String relayDeviceID = relay.optString("device_id", "").trim();
            String relayDeviceSecret = relay.optString("device_secret", "");
            if (relayURL.startsWith("https://") && !relayDeviceID.isEmpty()
                    && relayDeviceSecret.length() >= 16) {
                paired.relayUrl = relayURL;
                paired.relayDeviceId = relayDeviceID;
                paired.relayDeviceSecret = relayDeviceSecret;
            }
        }
        long now = System.currentTimeMillis();
        paired.clockOffsetSeconds = (info.serverTimeMillis - now) / 1000L;
        paired.lastSeen = now;
        try {
            AirSIMApi.Health health = new AirSIMApi(paired).health();
            if (health.deviceName != null && !health.deviceName.isBlank()) {
                paired.name = health.deviceName;
            }
            paired.manufacturer = health.manufacturer;
            paired.model = health.model;
            paired.phoneNumber = health.phoneNumber;
        } catch (Exception healthFailure) {
            // The route proof already established pairing. Health can lag while
            // the host starts its gateway; never throw away a valid pairing.
            paired.lastError = "已配对，健康检查待重试";
        }
        return paired;
    }

    private static SessionInfo fetchInfo(String host, int port) throws Exception {
        Response response = request(host, port, "GET", "/pair/v1/info", new byte[0], TIMEOUT_MS);
        if (response.status != 200) {
            throw new IOException(response.status == 404
                    ? "对方不是 AirSIM 配对网关" : "读取配对信息失败");
        }
        if (response.body == null || response.body.isBlank()) {
            throw new IOException("配对网关返回空响应（GET /pair/v1/info，HTTP "
                    + response.status + "）；请确认端口是安卓配对页显示的端口");
        }
        JSONObject body = new JSONObject(response.body);
        if (!"airsim-pair".equals(body.optString("product"))
                || body.optInt("version", 0) != 1) {
            throw new IOException("配对协议版本不兼容");
        }
        byte[] publicKey = PairingCrypto.decodeBase64URL(body.optString("server_public_key"));
        if (publicKey.length != 32) throw new IOException("配对公钥无效");
        SessionInfo info = new SessionInfo();
        info.sessionId = body.optString("session_id", "");
        info.serverPublicKey = publicKey;
        info.expiresAtMillis = body.optLong("expires_at", 0);
        info.serverTimeMillis = body.optLong("server_time", System.currentTimeMillis());
        if (info.sessionId.isEmpty() || info.sessionId.length() > 128
                || info.expiresAtMillis < System.currentTimeMillis() - 300_000L) {
            throw new IOException("配对窗口已过期，请在安卓端重新打开");
        }
        return info;
    }

    private static String pairingError(int status, String body) {
        String code = "";
        try {
            code = new JSONObject(body).optString("error", "");
        } catch (Exception ignored) {}
        if (status == 401) return "配对码错误或已过期";
        if (status == 403) return "安卓端只允许私有局域网或 VPN 地址";
        if (status == 410) return "配对窗口已过期，请在安卓端重新打开";
        if (status == 404) return "对方不是 AirSIM 配对网关";
        if (status == 400 || "invalid_session".equals(code)) return "配对会话无效，请重新扫描";
        return "配对失败（HTTP " + status + "）";
    }

    private static final class Response {
        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static Response request(String host, int port, String method, String path,
                                    byte[] body, int timeoutMs) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            OutputStream output = socket.getOutputStream();
            String header = method + " " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + ":" + port + "\r\n"
                    + "Accept: application/json\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            output.write(header.getBytes(StandardCharsets.US_ASCII));
            output.write(body);
            output.flush();
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            String statusLine = readLine(input);
            if (statusLine == null || !statusLine.startsWith("HTTP/1.")) {
                throw new IOException("无效的配对响应");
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
                int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
                if (length < 0 || length > MAX_RESPONSE) throw new IOException("配对响应过大");
                ByteArrayOutputStream bodyBuffer = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int remaining = length;
                while (remaining > 0) {
                    int count = input.read(buffer, 0, Math.min(buffer.length, remaining));
                    if (count < 0) throw new IOException("配对响应不完整");
                    bodyBuffer.write(buffer, 0, count);
                    remaining -= count;
                }
                responseBody = bodyBuffer.toString(StandardCharsets.UTF_8.name());
            }
            return new Response(status, responseBody);
        }
    }

    private static String readChunked(InputStream input) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(input);
            if (line == null) throw new IOException("配对分块响应不完整");
            int semicolon = line.indexOf(';');
            String sizeText = (semicolon < 0 ? line : line.substring(0, semicolon)).trim();
            int size;
            try {
                size = Integer.parseInt(sizeText, 16);
            } catch (NumberFormatException invalid) {
                throw new IOException("配对分块长度无效");
            }
            if (size < 0 || response.size() + size > MAX_RESPONSE) {
                throw new IOException("配对响应过大");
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
                if (count < 0) throw new IOException("配对分块响应不完整");
                read += count;
            }
            response.write(chunk, 0, size);
            String end = readLine(input);
            if (end == null || !end.isEmpty()) throw new IOException("配对分块响应无效");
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
        throw new IOException("配对响应头过大");
    }
}
