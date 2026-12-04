package com.airsim.remote;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/** Authenticated direct VoWLAN PCM socket. */
final class LocalPcmLink implements PcmLink {
    private static final int FRAME_BYTES = 320;
    private static final String READY = "AIRSIMREADY";

    private final RemoteHost host;
    private final byte[] secret;
    private Socket socket;
    private InputStream input;
    private OutputStream output;

    LocalPcmLink(RemoteHost host) {
        this.host = host;
        this.secret = host.secretBytes();
    }

    @Override public void open() throws Exception {
        if (secret.length != 32) throw new IOException("配对密钥无效");
        Socket created = new Socket();
        created.connect(new InetSocketAddress(host.host, host.pcmPort), 5_000);
        created.setSoTimeout(5_000);
        created.setTcpNoDelay(true);
        InputStream input = new BufferedInputStream(created.getInputStream());
        OutputStream output = created.getOutputStream();
        String nonce = nonce();
        long timestamp = System.currentTimeMillis() / 1000L + host.clockOffsetSeconds;
        String canonical = VoWLANAuth.canonicalRequest(
                "PCM", "/v1/pcm", new byte[0], timestamp, nonce);
        String signature = VoWLANAuth.sign(secret, canonical);
        String preface = "AIRSIMVWL1 " + timestamp + " " + nonce + " " + signature + "\n";
        output.write(preface.getBytes(StandardCharsets.US_ASCII));
        output.flush();
        byte[] expected = READY.getBytes(StandardCharsets.US_ASCII);
        byte[] ready = new byte[expected.length];
        int read = 0;
        while (read < ready.length) {
            int count = input.read(ready, read, ready.length - read);
            if (count < 0) throw new IOException("PCM 认证响应不完整");
            read += count;
        }
        if (!READY.equals(new String(ready, StandardCharsets.US_ASCII))) {
            throw new IOException("PCM 认证失败");
        }
        created.setSoTimeout(0);
        socket = created;
        this.input = input;
        this.output = output;
    }

    @Override public byte[] readFrame() throws Exception {
        byte[] frame = new byte[FRAME_BYTES];
        int read = 0;
        while (read < frame.length) {
            int count = input.read(frame, read, frame.length - read);
            if (count < 0) throw new IOException("PCM 下行已断开");
            read += count;
        }
        return frame;
    }

    @Override public void writeFrame(byte[] frame, int length) throws Exception {
        output.write(frame, 0, length);
        output.flush();
    }

    @Override public void close() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {}
        socket = null;
        input = null;
        output = null;
    }

    private static String nonce() {
        byte[] value = new byte[16];
        new SecureRandom().nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
