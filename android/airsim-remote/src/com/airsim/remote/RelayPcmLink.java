package com.airsim.remote;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Relay media WebSocket carrying raw 320-byte PCM16 frames. */
final class RelayPcmLink implements PcmLink {
    private static final int FRAME_BYTES = 320;
    private final RelayApi.RelayCall call;
    private final ArrayBlockingQueue<byte[]> downlink = new ArrayBlockingQueue<>(64);
    private volatile boolean running;
    private RelayWebSocket socket;
    private Thread reader;

    RelayPcmLink(RelayApi.RelayCall call) {
        this.call = call;
    }

    @Override public void open() throws Exception {
        if (!call.mediaReady()) throw new IOException("Relay 通话缺少媒体凭据");
        socket = RelayWebSocket.connect(URI.create(call.websocketUrl()));
        running = true;
        reader = new Thread(this::readLoop, "airsim-relay-pcm");
        reader.start();
    }

    private void readLoop() {
        try {
            while (running) {
                RelayWebSocket.Message message = socket.read();
                if (message.opcode() == 1) continue;
                byte[] payload = message.payload();
                for (int offset = 0; offset + FRAME_BYTES <= payload.length; offset += FRAME_BYTES) {
                    byte[] frame = new byte[FRAME_BYTES];
                    System.arraycopy(payload, offset, frame, 0, FRAME_BYTES);
                    if (!downlink.offer(frame)) {
                        downlink.poll();
                        downlink.offer(frame);
                    }
                }
            }
        } catch (Exception error) {
            if (running) downlink.clear();
        }
    }

    @Override public byte[] readFrame() throws Exception {
        return downlink.poll(1, TimeUnit.SECONDS);
    }

    @Override public void writeFrame(byte[] frame, int length) throws Exception {
        if (!running || socket == null) return;
        if (length == FRAME_BYTES) {
            socket.writeBinary(frame);
        } else {
            byte[] copy = new byte[length];
            System.arraycopy(frame, 0, copy, 0, length);
            socket.writeBinary(copy);
        }
    }

    @Override public void close() {
        running = false;
        if (socket != null) socket.close();
        if (reader != null) reader.interrupt();
        downlink.clear();
    }
}
