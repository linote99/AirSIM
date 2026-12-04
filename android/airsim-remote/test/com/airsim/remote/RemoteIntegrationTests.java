package com.airsim.remote;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** End-to-end pairing/signing test against a minimal in-process AirSIM host. */
public final class RemoteIntegrationTests {
    public static void main(String[] args) throws Exception {
        String secret = PairingCrypto.base64URL(PairingCrypto.randomSecret());
        try (FakeHost host = new FakeHost("127.0.0.1", "123456", secret)) {
            RemoteHost paired = PairingClient.pairManual("127.0.0.1", host.port(),
                    "123456", secret);
            if (!paired.usable()) throw new AssertionError("paired host is not usable");
            if (!"agent-test-1".equals(paired.agentId)) {
                throw new AssertionError("unexpected agent id: " + paired.agentId);
            }
            if (!"Test Phone".equals(paired.name)) {
                throw new AssertionError("health name was not applied: " + paired.name);
            }
            AirSIMApi api = new AirSIMApi(paired);
            AirSIMApi.Health health = api.health();
            if (!"agent-test-1".equals(health.agentId)) {
                throw new AssertionError("health identity mismatch");
            }
            JSONObject status = api.status();
            if (status.optLong("revision", -1) != 7) {
                throw new AssertionError("status revision missing");
            }
            JSONObject event = api.events(7, 1_000);
            if (event.optLong("revision", -1) != 7) {
                throw new AssertionError("event revision missing");
            }
            AirSIMApi.DialReceipt receipt = api.dial("+10086",
                    "11111111-1111-4111-8111-111111111111", "");
            if (!"android-1".equals(receipt.androidId) || !"backend-1".equals(receipt.backendId)) {
                throw new AssertionError("dial receipt missing");
            }
            JSONArray messages = api.messages();
            if (messages.length() != 1
                    || !"sms-1".equals(messages.getJSONObject(0).optString("delivery_id"))) {
                throw new AssertionError("SMS payload mismatch");
            }
            JSONObject sent = api.sendSms("+10010", "hello");
            if (!sent.optBoolean("sent")) throw new AssertionError("SMS send rejected");
            api.acknowledgeSms(new JSONArray().put("sms-1"));
            host.emptyStatus();
            try {
                api.status();
                throw new AssertionError("empty status response was accepted");
            } catch (Exception expected) {
                String message = expected.getMessage() == null ? "" : expected.getMessage();
                if (!message.contains("空响应") || !message.contains("/api/calls/status")) {
                    throw new AssertionError("unhelpful empty-response error: " + message);
                }
            }
            System.out.println("AirSIM remote integration tests passed");
        }
    }

    static final class FakeHost implements AutoCloseable {
        private static final String AGENT = "agent-test-1";
        private final String sessionId = "session-test-1";
        private final String code;
        private final String expectedSecret;
        private final PairingCrypto.KeyMaterial keys;
        private final ServerSocket server;
        private final ServerSocket pcmServer;
        private final Thread thread;
        private final Thread pcmThread;
        private final String host;
        private volatile boolean running = true;
        private volatile byte[] secretBytes;
        private volatile String callState = "idle";
        private volatile long revision = 7;
        private volatile boolean emptyStatus;

        FakeHost(String host, String code, String secret) throws Exception {
            this(host, 0, code, secret);
        }

        FakeHost(String host, int port, String code, String secret) throws Exception {
            this.host = host;
            this.code = code;
            this.expectedSecret = secret;
            this.keys = PairingCrypto.generateKeyMaterial();
            this.server = new ServerSocket(port, 20, InetAddress.getByName(host));
            this.pcmServer = new ServerSocket(0, 10, InetAddress.getByName(host));
            this.thread = new Thread(this::acceptLoop, "fake-airsim-host");
            this.thread.start();
            this.pcmThread = new Thread(this::pcmLoop, "fake-airsim-pcm");
            this.pcmThread.start();
        }

        int port() {
            return server.getLocalPort();
        }

        int pcmPort() {
            return pcmServer.getLocalPort();
        }

        void emptyStatus() {
            emptyStatus = true;
        }

        private void pcmLoop() {
            while (running) {
                try (Socket socket = pcmServer.accept()) {
                    socket.setSoTimeout(5_000);
                    BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
                    String preface = readLfLine(input);
                    if (preface == null) continue;
                    String[] fields = preface.split(" ", -1);
                    if (fields.length != 4 || secretBytes == null) continue;
                    String canonical = VoWLANAuth.canonicalRequest(
                            "PCM", "/v1/pcm", new byte[0],
                            Long.parseLong(fields[1]), fields[2]);
                    boolean verified = VoWLANAuth.verify(secretBytes, fields[3], canonical);
                    System.out.println("FAKE_PCM preamble=" + fields[0] + " verified=" + verified);
                    if (!verified) continue;
                    OutputStream output = socket.getOutputStream();
                    output.write("AIRSIMREADY".getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                    socket.setSoTimeout(0);
                    Thread sender = new Thread(() -> {
                        byte[] silence = new byte[320];
                        try {
                            while (running && !socket.isClosed()) {
                                output.write(silence);
                                output.flush();
                                Thread.sleep(20);
                            }
                        } catch (Exception ignored) {}
                    }, "fake-airsim-pcm-sender");
                    sender.start();
                    byte[] frame = new byte[320];
                    while (running && input.read(frame) >= 0) {
                        // Consume uplink; the test only needs a live duplex path.
                    }
                } catch (Exception ignored) {
                    if (!running) return;
                }
            }
        }

        private void acceptLoop() {
            while (running) {
                try (Socket socket = server.accept()) {
                    handle(socket);
                } catch (Exception error) {
                    if (running) error.printStackTrace(System.err);
                }
            }
        }

        private void handle(Socket socket) throws Exception {
            socket.setSoTimeout(10_000);
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            String requestLine = readLine(input);
            if (requestLine == null) return;
            String[] first = requestLine.split(" ", 3);
            if (first.length < 2) return;
            String method = first[0];
            String path = first[1];
            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
            int length = Integer.parseInt(headers.getOrDefault("content-length", "0"));
            byte[] body = new byte[length];
            int offset = 0;
            while (offset < body.length) {
                int count = input.read(body, offset, body.length - offset);
                if (count < 0) throw new IOException("incomplete body");
                offset += count;
            }
            if ("/fake/ring".equals(path)) {
                callState = "incoming";
                revision++;
                respond(socket, 200, "{}");
                return;
            }
            if ("/fake/active".equals(path)) {
                callState = "active";
                revision++;
                respond(socket, 200, "{}");
                return;
            }
            if ("/fake/idle".equals(path)) {
                callState = "idle";
                revision++;
                respond(socket, 200, "{}");
                return;
            }
            if ("/fake/empty-status".equals(path)) {
                emptyStatus = true;
                respond(socket, 200, "{}");
                return;
            }
            if ("/pair/v1/info".equals(path)) {
                respond(socket, 200, new JSONObject()
                        .put("product", "airsim-pair").put("version", 1)
                        .put("session_id", sessionId)
                        .put("server_public_key", PairingCrypto.base64URL(keys.publicRaw))
                        .put("expires_at", System.currentTimeMillis() + 120_000L)
                        .put("server_time", System.currentTimeMillis()).toString());
                return;
            }
            if ("/pair/v1/claim".equals(path)) {
                JSONObject claim = new JSONObject(new String(body, StandardCharsets.UTF_8));
                byte[] clientPublic = PairingCrypto.decodeBase64URL(
                        claim.getString("client_public_key"));
                String clientKey = claim.getString("client_public_key");
                byte[] shared = PairingCrypto.sharedSecret(keys.privateRaw, clientPublic);
                byte[] key = PairingCrypto.deriveKey(shared, sessionId, code);
                byte[] plaintext = PairingCrypto.open(
                        PairingCrypto.decodeBase64URL(claim.getString("sealed_registration")),
                        key, sessionId);
                JSONObject registration = new JSONObject(
                        new String(plaintext, StandardCharsets.UTF_8));
                if (!registration.optBoolean("airsim_remote_client", false)) {
                    respond(socket, 400, "{\"error\":\"missing_remote_client_flag\"}");
                    return;
                }
                String registeredSecret = registration.optString("vowlan_secret");
                if (expectedSecret != null && !expectedSecret.equals(registeredSecret)) {
                    respond(socket, 401, "{\"error\":\"pairing_auth_failed\"}");
                    return;
                }
                secretBytes = PairingCrypto.decodeBase64URL(registeredSecret);
                String proof = VoWLANAuth.sign(secretBytes,
                        "AIRSIM-DIRECT1\n" + sessionId + "\n" + clientKey + "\n" + AGENT
                                + "\n" + port() + "\n" + pcmPort());
                respond(socket, 200, new JSONObject()
                        .put("configured", true).put("agent_id", AGENT)
                        .put("control_port", port()).put("pcm_port", pcmPort())
                        .put("route_proof", proof).toString());
                return;
            }
            String nonce = headers.get("x-airsim-vowlan-nonce");
            String timestamp = headers.get("x-airsim-vowlan-timestamp");
            String signature = headers.get("x-airsim-vowlan-signature");
            if (secretBytes == null || nonce == null || timestamp == null || signature == null
                    || !VoWLANAuth.verify(secretBytes, signature,
                    VoWLANAuth.canonicalRequest(method, path, body,
                            Long.parseLong(timestamp), nonce))) {
                respond(socket, 401, "{\"error\":\"authentication_failed\"}");
                return;
            }
            if ("/v1/health".equals(path)) {
                String healthProof = VoWLANAuth.sign(secretBytes,
                        "AIRSIM-HEALTH1\n" + nonce + "\n" + AGENT);
                respond(socket, 200, new JSONObject()
                        .put("ok", true).put("transport", "vowlan").put("version", 1)
                        .put("agent_id", AGENT).put("identity_proof", healthProof)
                        .put("device_name", "Test Phone").put("manufacturer", "Test")
                        .put("model", "T1").put("phone_number", "+10086")
                        .put("sim_slots", new JSONArray()).toString());
            } else if ("/api/calls/status".equals(path)) {
                respond(socket, 200, emptyStatus ? "" : status().toString());
            } else if (path.startsWith("/api/calls/events")) {
                respond(socket, 200, status().toString());
            } else if ("/api/calls/answer".equals(path)) {
                callState = "active";
                revision++;
                respond(socket, 200, "{\"answered\":true}");
            } else if ("/api/calls/reject".equals(path)
                    || "/api/calls/hangup".equals(path)) {
                callState = "idle";
                revision++;
                respond(socket, 200, "{\"ended\":true}");
            } else if ("/api/calls/dial".equals(path)) {
                JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
                String operation = request.optString("operation_id");
                String proof = VoWLANAuth.sign(secretBytes,
                        "AIRSIM-DIAL1\n" + nonce + "\n" + operation
                                + "\nandroid-1\nbackend-1");
                respond(socket, 200, new JSONObject()
                        .put("operation_id", operation).put("android_id", "android-1")
                        .put("backend_id", "backend-1").put("operation_proof", proof).toString());
            } else if ("/api/sms".equals(path)) {
                respond(socket, 200, new JSONArray().put(new JSONObject()
                        .put("delivery_id", "sms-1").put("sender", "+10086")
                        .put("content", "hello").put("sim_slot", "SIM 1")
                        .put("timestamp", "2026-12-02T10:00:00Z")).toString());
            } else if ("/api/sms/send".equals(path)) {
                respond(socket, 200, "{\"sent\":true,\"segments\":1}");
            } else if ("/api/sms/ack".equals(path)) {
                respond(socket, 200, "{\"accepted\":true}");
            } else if ("/api/calls/audio/mute".equals(path)) {
                respond(socket, 200, "{\"muted\":false}");
            } else {
                respond(socket, 200, "{}");
            }
        }

        private JSONObject status() throws Exception {
            Object active = JSONObject.NULL;
            if (!"idle".equals(callState)) {
                active = new JSONObject()
                        .put("id", "android-1")
                        .put("android_id", "android-1")
                        .put("index", 1)
                        .put("direction", "incoming")
                        .put("state", callState)
                        .put("number", "+10086")
                        .put("slot_index", 0)
                        .put("missed", false)
                        .put("started_at", "2026-12-02T10:00:00Z")
                        .put("updated_at", "2026-12-02T10:00:01Z");
            }
            return new JSONObject().put("active", active)
                    .put("history", new JSONArray()).put("polling", false)
                    .put("event_driven", true).put("revision", revision);
        }

        private static void respond(Socket socket, int status, String body) throws IOException {
            byte[] encoded = body.getBytes(StandardCharsets.UTF_8);
            OutputStream output = socket.getOutputStream();
            output.write(("HTTP/1.1 " + status + " OK\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + encoded.length + "\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            output.write(encoded);
            output.flush();
        }

        private static String readLfLine(InputStream input) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int value;
            while ((value = input.read()) >= 0) {
                if (value == '\n') return line.toString("US-ASCII");
                if (line.size() >= 1_024) throw new IOException("line too large");
                line.write(value);
            }
            return null;
        }

        private static String readLine(InputStream input) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int previous = -1;
            while (line.size() < 8_192) {
                int value = input.read();
                if (value < 0) return line.size() == 0 ? null : line.toString("US-ASCII");
                if (previous == '\r' && value == '\n') {
                    byte[] bytes = line.toByteArray();
                    return new String(bytes, 0, Math.max(0, bytes.length - 1),
                            StandardCharsets.US_ASCII);
                }
                line.write(value);
                previous = value;
            }
            throw new IOException("header too large");
        }

        @Override public void close() throws Exception {
            running = false;
            server.close();
            pcmServer.close();
            thread.join(1_000);
            pcmThread.join(1_000);
        }
    }
}
