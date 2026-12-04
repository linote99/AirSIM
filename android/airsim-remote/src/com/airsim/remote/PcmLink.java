package com.airsim.remote;

/** Full-duplex 8 kHz mono PCM16 link used by the audio engine. */
interface PcmLink extends AutoCloseable {
    void open() throws Exception;

    byte[] readFrame() throws Exception;

    void writeFrame(byte[] frame, int length) throws Exception;

    @Override void close();
}
