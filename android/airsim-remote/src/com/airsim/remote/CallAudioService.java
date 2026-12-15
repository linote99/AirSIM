package com.airsim.remote;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground microphone service so remote call audio survives screen lock. */
public final class CallAudioService extends Service {
    public static final String EXTRA_PREWARM = "prewarm";
    public static final String EXTRA_HOST_ID = "host_id";
    public static final String EXTRA_CALL_ID = "call_id";
    public static final String EXTRA_RELAY_CALL_UUID = "relay_call_uuid";
    public static final String EXTRA_RELAY_GENERATION = "relay_generation";
    public static final String EXTRA_RELAY_SECRET = "relay_call_secret";
    public static final String EXTRA_RELAY_MEDIA_URL = "relay_media_url";
    public static final String EXTRA_RELAY_AGENT_ID = "relay_agent_id";
    private static volatile CallAudioService instance;
    private static volatile String audioState = "未启动";
    private static volatile boolean muted;
    private static volatile boolean speaker;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile CallAudioSession session;
    private volatile String currentHostId = "";
    private volatile String currentCallId = "";
    private volatile boolean foregroundReady;
    private volatile int foregroundType;
    private static volatile boolean micForeground;

    public static void start(Context context, String hostId, String callId) {
        Intent intent = new Intent(context, CallAudioService.class)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_CALL_ID, callId);
        try {
            context.startForegroundService(intent);
        } catch (RuntimeException error) {
            android.util.Log.w("AirSIMRemote", "audio service start deferred: "
                    + error.getClass().getSimpleName());
            DebugLog.log(context, "audio", "service start deferred", error);
        }
    }

    /**
     * v48: establish the microphone foreground service early --
     * at ringing / dialing / answer time, while Telecom still
     * grants the app an exemption window. Starting it only once
     * the gateway reports active (seconds later, system in-call
     * UI in front, app backgrounded) got the microphone type
     * rejected on ColorOS ("app must be in the eligible state"),
     * the remoteMessaging fallback then had its mic silenced by
     * the OS: uplink frames flowed but were all zero
     * (windowPeak=0 for the whole call). Prewarming only holds
     * the FGS; the PCM session still starts on active.
     */
    public static void prewarm(Context context) {
        // v49: always send; onStartCommand retries the microphone
        // upgrade while not yet micForeground (e.g. from the
        // transparent MicHoldActivity while the app is visible).
        Intent intent = new Intent(context, CallAudioService.class)
                .putExtra(EXTRA_PREWARM, true);
        try {
            context.startForegroundService(intent);
            DebugLog.log(context, "audio", "prewarm requested");
            if (!micForeground
                    && !(context instanceof MicHoldActivity)) {
                launchMicTrampoline(context);
            }
        } catch (RuntimeException error) {
            DebugLog.log(context, "audio", "prewarm deferred", error);
        }
    }

    /** v49: brief transparent activity so the app is visible
     *  while the microphone FGS type is established. */
    public static void launchMicTrampoline(Context context) {
        try {
            Intent trampoline = new Intent(context,
                    MicHoldActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            context.startActivity(trampoline);
            DebugLog.log(context, "audio",
                    "mic trampoline launch requested");
        } catch (RuntimeException error) {
            DebugLog.log(context, "audio",
                    "mic trampoline launch failed", error);
        }
    }

    public static boolean micForeground() {
        return micForeground;
    }

    public static void startRelay(Context context, String hostId, String callId,
                                  RelayApi.RelayCall call) {
        Intent intent = new Intent(context, CallAudioService.class)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_CALL_ID, callId)
                .putExtra(EXTRA_RELAY_CALL_UUID, call.callUuid)
                .putExtra(EXTRA_RELAY_GENERATION, call.generation)
                .putExtra(EXTRA_RELAY_SECRET, call.callSecret)
                .putExtra(EXTRA_RELAY_MEDIA_URL, call.mediaUrl)
                .putExtra(EXTRA_RELAY_AGENT_ID, call.agentId);
        try {
            context.startForegroundService(intent);
        } catch (RuntimeException error) {
            android.util.Log.w("AirSIMRemote", "relay audio service start deferred: "
                    + error.getClass().getSimpleName());
            DebugLog.log(context, "audio", "relay service start deferred", error);
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, CallAudioService.class));
        } catch (RuntimeException error) {
            DebugLog.log(context, "audio", "stop failed", error);
        }
    }

    public static boolean isRunning() {
        return instance != null;
    }

    public static String status() {
        return audioState;
    }

    public static boolean isMuted() {
        return muted;
    }

    public static boolean isSpeaker() {
        return speaker;
    }

    public static void setMuted(boolean value) {
        muted = value;
        CallAudioService active = instance;
        if (active != null && active.session != null) active.session.setMuted(value);
    }

    public static void setSpeaker(boolean value) {
        speaker = value;
        CallAudioService active = instance;
        if (active != null && active.session != null) active.session.setSpeaker(value);
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        CallNotifier.ensureChannels(this);
        enterForeground(genericNotification());
    }

    /**
     * v48: try phoneCall|microphone first -- with an active
     * Telecom call (managed account, MANAGE_OWN_CALLS held) the
     * phoneCall type is the VoIP exemption path and should also
     * satisfy the microphone type's eligible-state requirement.
     * Then microphone alone, phoneCall alone, and only as a
     * last resort remoteMessaging (mic may be silenced; logged
     * loudly and retried on every onStartCommand).
     */
    private void enterForeground(Notification notification) {
        int mic = Build.VERSION.SDK_INT >= 30
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0;
        int call = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL : 0;
        int msg = Build.VERSION.SDK_INT >= 34
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING : 0;
        int[] attempts = {call | mic, mic, call, msg, 0};
        String[] names = {"phoneCall|microphone", "microphone",
                "phoneCall", "remoteMessaging", "none"};
        for (int i = 0; i < attempts.length; i++) {
            if (attempts[i] == 0 && i < attempts.length - 1) continue;
            try {
                if (Build.VERSION.SDK_INT >= 34 && attempts[i] != 0) {
                    startForeground(CallNotifier.AUDIO_ID, notification,
                            attempts[i]);
                } else if (Build.VERSION.SDK_INT >= 30
                        && attempts[i] != 0) {
                    startForeground(CallNotifier.AUDIO_ID, notification,
                            attempts[i]);
                } else {
                    startForeground(CallNotifier.AUDIO_ID, notification);
                }
                foregroundReady = true;
                foregroundType = attempts[i];
                micForeground = mic != 0 && (attempts[i] & mic) != 0;
                DebugLog.log(this, "audio", "foreground ok type="
                        + names[i] + " micForeground=" + micForeground
                        + (micForeground ? ""
                                : " WARNING mic may be silenced, uplink"
                                        + " windowPeak will stay 0"));
                return;
            } catch (RuntimeException error) {
                DebugLog.log(this, "audio", "foreground type "
                        + names[i] + " rejected", error);
            }
        }
        DebugLog.log(this, "audio",
                "all foreground types rejected, stopping");
        stopSelf();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !foregroundReady) return START_NOT_STICKY;
        if (!micForeground) {
            // Eligibility can appear once the Telecom call is
            // active; retry the microphone type on each start.
            DebugLog.log(this, "audio",
                    "retrying microphone foreground upgrade");
            enterForeground(genericNotification());
        }
        if (intent.getBooleanExtra(EXTRA_PREWARM, false)
                && intent.getStringExtra(EXTRA_HOST_ID) == null) {
            DebugLog.log(this, "audio", "prewarm holding foreground"
                    + " micForeground=" + micForeground);
            return START_NOT_STICKY;
        }
        String hostId = intent.getStringExtra(EXTRA_HOST_ID);
        String callId = intent.getStringExtra(EXTRA_CALL_ID);
        RemoteHost host = findHost(hostId);
        if (host == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (session != null && host.agentId.equals(currentHostId)) {
            // v47: system UI and the (formerly double-popped) app
            // page can both start audio, sometimes under different
            // call ids (id changes on answer). Replacing the live
            // session tore down the uplink mid-call; keep the
            // running session for the same host.
            DebugLog.log(this, "audio", "session start ignored, already"
                    + " running currentCallId=" + currentCallId
                    + " requestedCallId=" + callId);
            updateNotification(host, currentCallId);
            return START_NOT_STICKY;
        }
        DebugLog.log(this, "audio", "session start relay="
                + (intent.getStringExtra(EXTRA_RELAY_CALL_UUID) != null));
        currentHostId = host.agentId;
        currentCallId = callId == null ? "" : callId;
        DebugLog.log(this, "audio", "session start mutedBefore=" + muted
                + " speakerBefore=" + speaker + " (reset to unmuted)");
        muted = false;
        speaker = false;
        audioState = "正在连接";
        updateNotification(host, currentCallId);
        CallAudioSession previous = session;
        if (previous != null) previous.stop();
        String relayUuid = intent.getStringExtra(EXTRA_RELAY_CALL_UUID);
        String relaySecret = intent.getStringExtra(EXTRA_RELAY_SECRET);
        String relayMediaURL = intent.getStringExtra(EXTRA_RELAY_MEDIA_URL);
        PcmLink link;
        if (relayUuid != null && !relayUuid.isBlank()
                && relaySecret != null && !relaySecret.isBlank()
                && relayMediaURL != null && !relayMediaURL.isBlank()) {
            RelayApi.RelayCall relayCall = new RelayApi.RelayCall();
            relayCall.callId = currentCallId;
            relayCall.callUuid = relayUuid;
            relayCall.generation = Math.max(1,
                    intent.getLongExtra(EXTRA_RELAY_GENERATION, 1));
            relayCall.callSecret = relaySecret;
            relayCall.mediaUrl = relayMediaURL;
            relayCall.agentId = intent.getStringExtra(EXTRA_RELAY_AGENT_ID);
            link = new RelayPcmLink(relayCall);
        } else {
            link = new LocalPcmLink(host);
        }
        CallAudioSession created = new CallAudioSession(this, link,
                new CallAudioSession.Listener() {
                    @Override public void onState(String state) {
                        audioState = state;
                    }

                    @Override public void onError(String message) {
                        audioState = message == null ? "音频不可用" : message;
                        android.util.Log.w("AirSIMRemote", "audio session failed: " + audioState);
                        DebugLog.log(CallAudioService.this, "audio",
                                "session error " + audioState);
                    }
                });
        created.setMuted(muted);
        created.setSpeaker(speaker);
        session = created;
        worker.execute(() -> {
            if (!created.start()) {
                audioState = "音频连接失败";
                CallAudioService active = instance;
                if (active != null && active.session == created) {
                    active.stopSelf();
                }
            }
        });
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onDestroy() {
        CallAudioSession active = session;
        session = null;
        if (active != null) active.stop();
        if (instance == this) instance = null;
        foregroundReady = false;
        worker.shutdownNow();
        audioState = "已停止";
        CallNotifier.clearAudio(this);
        super.onDestroy();
    }

    private RemoteHost findHost(String hostId) {
        HostStore store = new HostStore(this);
        RemoteHost host = store.active();
        if (host == null || hostId == null || hostId.isEmpty()
                || hostId.equals(host.agentId)) return host;
        for (RemoteHost item : store.hosts()) if (hostId.equals(item.agentId)) return item;
        return null;
    }

    private void updateNotification(RemoteHost host, String callId) {
        RemoteState.ActiveCall call = RemoteState.active;
        if (call == null || !call.id.equals(callId)) call = null;
        Notification notification = CallNotifier.audioNotification(this, host, call);
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        if (manager != null) manager.notify(CallNotifier.AUDIO_ID, notification);
    }

    private Notification genericNotification() {
        Intent screen = new Intent(this, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, CallNotifier.AUDIO_ID, screen,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CallNotifier.AUDIO_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("AirSIM 通话音频")
                .setContentText("正在建立双向音频")
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }
}
