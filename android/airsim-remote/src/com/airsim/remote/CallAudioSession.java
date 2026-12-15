package com.airsim.remote;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;

import java.io.IOException;

/** Full-duplex 8 kHz PCM16 audio over a local or Relay PcmLink. */
public final class CallAudioSession {
    public interface Listener {
        void onState(String state);
        void onError(String message);
    }

    private static final int SAMPLE_RATE = 8_000;
    private static final int FRAME_BYTES = 320;

    private final Context context;
    private final PcmLink link;
    private final Listener listener;
    private volatile boolean running;
    private volatile boolean muted;
    private volatile boolean speaker;
    private AudioRecord recorder;
    private AudioTrack player;
    private AudioManager audioManager;
    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {};
    private Thread captureThread;
    private Thread playbackThread;
    private int recorderSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION;
    private int silenceSwitches;

    public CallAudioSession(Context context, PcmLink link, Listener listener) {
        this.context = context.getApplicationContext();
        this.link = link;
        this.listener = listener;
    }

    public synchronized boolean start() {
        if (running) return true;
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            listener.onError("缺少麦克风权限");
            return false;
        }
        try {
            link.open();
            configureAudio();
            running = true;
            captureThread = new Thread(this::captureLoop, "airsim-remote-uplink");
            playbackThread = new Thread(this::playbackLoop, "airsim-remote-downlink");
            captureThread.start();
            playbackThread.start();
            listener.onState(link instanceof RelayPcmLink
                    ? "Relay 双向音频已连接" : "VoWLAN 双向音频已连接");
            return true;
        } catch (Exception error) {
            listener.onError(error.getMessage() == null
                    ? "音频连接失败" : error.getMessage());
            stop();
            return false;
        }
    }

    private void configureAudio() throws IOException {
        audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audioManager != null) {
            int focus;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                focus = audioManager.requestAudioFocus(new AudioFocusRequest.Builder(
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setOnAudioFocusChangeListener(focusListener)
                        .build());
            } else {
                focus = audioManager.requestAudioFocus(focusListener,
                        AudioManager.STREAM_VOICE_CALL,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setSpeakerphoneOn(speaker);
            // v47: a Telecom system-UI call can leave the global
            // microphone mute on; capture then reads pure silence
            // and the caller hears nothing. Clear it unless the
            // user explicitly muted in-app.
            boolean micMuted = audioManager.isMicrophoneMute();
            if (micMuted && !muted) {
                try { audioManager.setMicrophoneMute(false); }
                catch (RuntimeException ignored) {}
            }
            DebugLog.log(context, "audio", "configure focus=" + focus
                    + " mode=" + audioManager.getMode()
                    + " micMutedBefore=" + micMuted
                    + " micMutedAfter=" + audioManager.isMicrophoneMute()
                    + " muted=" + muted + " speaker=" + speaker);
        }
        recorder = createRecorder(recorderSource);
        if (recorder == null) {
            int alternate = recorderSource == MediaRecorder.AudioSource.MIC
                    ? MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    : MediaRecorder.AudioSource.MIC;
            recorder = createRecorder(alternate);
            if (recorder != null) recorderSource = alternate;
        }
        if (recorder == null) throw new IOException("麦克风不可用");
        recorder.startRecording();
        DebugLog.log(context, "audio", "recorder started source="
                + recorderSource + " state=" + recorder.getState()
                + " recordingState=" + recorder.getRecordingState());

        int minTrack = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int trackBuffer = Math.max(minTrack > 0 ? minTrack : FRAME_BYTES * 4, FRAME_BYTES * 4);
        try {
            player = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(trackBuffer)
                    .build();
        } catch (RuntimeException unsupported) {
            player = new AudioTrack(AudioManager.STREAM_VOICE_CALL, SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    trackBuffer, AudioTrack.MODE_STREAM);
        }
        if (player.getState() != AudioTrack.STATE_INITIALIZED) {
            player.release();
            player = null;
            throw new IOException("扬声器不可用");
        }
        player.play();
    }

    private AudioRecord createRecorder(int source) {
        int minRecord = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int recordBuffer = Math.max(minRecord > 0 ? minRecord : FRAME_BYTES * 4,
                FRAME_BYTES * 4);
        try {
            AudioRecord created = new AudioRecord(source, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, recordBuffer);
            if (created.getState() != AudioRecord.STATE_INITIALIZED) {
                created.release();
                return null;
            }
            return created;
        } catch (RuntimeException error) {
            DebugLog.log(context, "audio", "recorder create failed source="
                    + source, error);
            return null;
        }
    }

    /** v47 silence watchdog: with a Telecom system-UI call active,
     *  VOICE_COMMUNICATION capture can be routed/silenced by audio
     *  policy (and vice versa). If uplink frames are all zero for
     *  a few seconds, recreate the recorder on the other source. */
    private boolean switchRecorderSource() {
        // v49 cycle: VOICE_COMMUNICATION(7) -> MIC(1) ->
        // VOICE_CALL(4, may need CAPTURE_AUDIO_OUTPUT) -> 7.
        int alternate = recorderSource
                == MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ? MediaRecorder.AudioSource.MIC
                : recorderSource == MediaRecorder.AudioSource.MIC
                        ? MediaRecorder.AudioSource.VOICE_CALL
                        : MediaRecorder.AudioSource.VOICE_COMMUNICATION;
        AudioRecord created = createRecorder(alternate);
        if (created == null) return false;
        AudioRecord previous = recorder;
        recorder = created;
        recorderSource = alternate;
        try { created.startRecording(); } catch (RuntimeException error) {
            DebugLog.log(context, "audio", "recorder switch start failed", error);
            return false;
        }
        if (previous != null) {
            try { previous.stop(); } catch (RuntimeException ignored) {}
            previous.release();
        }
        if (audioManager != null && !muted && audioManager.isMicrophoneMute()) {
            try { audioManager.setMicrophoneMute(false); }
            catch (RuntimeException ignored) {}
        }
        DebugLog.log(context, "audio", "recorder source switched to "
                + recorderSource + " recordingState="
                + created.getRecordingState());
        return true;
    }

    private void captureLoop() {
        byte[] frame = new byte[FRAME_BYTES];
        long framesSent = 0;
        long framesMuted = 0;
        long windowFrames = 0;
        int windowPeak = 0;
        long windowStarted = System.currentTimeMillis();
        long silentSince = 0;
        int readErrors = 0;
        try {
            while (running) {
                AudioRecord current = recorder;
                if (current == null) break;
                int count = current.read(frame, 0, frame.length);
                if (count <= 0) {
                    // v47: a transient read error (route change,
                    // focus loss) must not silently kill uplink
                    // for the rest of the call.
                    readErrors++;
                    DebugLog.log(context, "audio", "uplink read error count="
                            + count + " errors=" + readErrors);
                    if (readErrors >= 50) break;
                    Thread.sleep(20);
                    continue;
                }
                readErrors = 0;
                int peak = 0;
                for (int i = 0; i + 1 < count; i += 2) {
                    int sample = (frame[i] & 0xff) | (frame[i + 1] << 8);
                    int magnitude = Math.abs(sample);
                    if (magnitude > peak) peak = magnitude;
                }
                if (peak > windowPeak) windowPeak = peak;
                windowFrames++;
                long now = System.currentTimeMillis();
                if (!muted && peak == 0) {
                    if (silentSince == 0) silentSince = now;
                    if (now - silentSince > 3_000 && silenceSwitches < 2) {
                        silenceSwitches++;
                        DebugLog.log(context, "audio",
                                "uplink silence detected, switching source"
                                + " attempt=" + silenceSwitches);
                        silentSince = 0;
                        switchRecorderSource();
                    }
                } else if (peak > 0) {
                    silentSince = 0;
                }
                if (muted) {
                    framesMuted++;
                } else {
                    link.writeFrame(frame, count);
                    framesSent++;
                }
                if (now - windowStarted >= 5_000) {
                    DebugLog.log(context, "audio", "uplink framesSent="
                            + framesSent + " framesMuted=" + framesMuted
                            + " windowFrames=" + windowFrames
                            + " windowPeak=" + windowPeak
                            + " muted=" + muted + " source=" + recorderSource
                            + " micMuted=" + (audioManager != null
                                    && audioManager.isMicrophoneMute())
                            + " micForeground="
                            + CallAudioService.micForeground()
                            + (windowPeak == 0 && !muted
                                    && !CallAudioService.micForeground()
                                    ? " SILENCED-BY-OS(no mic FGS)" : ""));
                    windowFrames = 0;
                    windowPeak = 0;
                    windowStarted = now;
                }
            }
        } catch (Exception error) {
            DebugLog.log(context, "audio", "uplink loop ended framesSent="
                    + framesSent, error);
            if (running) listener.onError("麦克风上行中断");
        }
    }

    private void playbackLoop() {
        try {
            while (running) {
                byte[] frame = link.readFrame();
                if (frame == null) continue;
                player.write(frame, 0, frame.length, AudioTrack.WRITE_BLOCKING);
            }
        } catch (Exception error) {
            if (running) listener.onError("下行音频中断");
        }
    }

    public void setMuted(boolean value) {
        muted = value;
    }

    public boolean isMuted() {
        return muted;
    }

    public void setSpeaker(boolean value) {
        speaker = value;
        if (audioManager != null) audioManager.setSpeakerphoneOn(value);
    }

    public boolean isSpeaker() {
        return speaker;
    }

    public synchronized void stop() {
        running = false;
        link.close();
        if (recorder != null) {
            try {
                if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop();
                }
            } catch (RuntimeException ignored) {}
            recorder.release();
            recorder = null;
        }
        if (player != null) {
            try {
                if (player.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) player.stop();
            } catch (RuntimeException ignored) {}
            player.release();
            player = null;
        }
        if (audioManager != null) {
            try {
                audioManager.setSpeakerphoneOn(false);
                audioManager.setMode(AudioManager.MODE_NORMAL);
                audioManager.abandonAudioFocus(focusListener);
            } catch (RuntimeException ignored) {}
            audioManager = null;
        }
        if (captureThread != null) captureThread.interrupt();
        if (playbackThread != null) playbackThread.interrupt();
        captureThread = null;
        playbackThread = null;
    }
}
