package com.airsim.remote;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground long-poll of the paired Android host while the app is not open. */
public final class RemoteConnectionService extends Service {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean running;
    private volatile String notifiedCallId = "";
    private HostStore hosts;
    private CallHistoryStore callHistory;
    private MessageStore messages;

    public static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, RemoteConnectionService.class));
        } catch (RuntimeException error) {
            android.util.Log.w("AirSIMRemote", "poll service start deferred: "
                    + error.getClass().getSimpleName());
            DebugLog.log(context, "gateway", "poll service start deferred", error);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, RemoteConnectionService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        hosts = new HostStore(this);
        callHistory = new CallHistoryStore(this);
        messages = new MessageStore(this);
        try {
            startForeground(CallNotifier.STATUS_ID,
                    statusNotification("AirSIM 正在连接", "等待已配对设备"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        } catch (RuntimeException error) {
            DebugLog.log(this, "gateway", "poll foreground rejected, "
                    + "trying fallback", error);
            try {
                startForeground(CallNotifier.STATUS_ID,
                        statusNotification("AirSIM 正在连接", "等待已配对设备"));
            } catch (RuntimeException fallbackError) {
                DebugLog.logCrash(this, Thread.currentThread(), fallbackError);
                stopSelf();
                return;
            }
        }
        running = true;
        worker.execute(() -> {
            try {
                loop();
            } catch (Throwable error) {
                DebugLog.logCrash(this, Thread.currentThread(), error);
            }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onDestroy() {
        running = false;
        worker.shutdownNow();
        super.onDestroy();
    }

    private void loop() {
        long lastSms = 0;
        while (running) {
            RemoteHost host = hosts.active();
            if (host == null) {
                RemoteState.setUnpaired();
                updateStatus("AirSIM 尚未配对", "请在 App 内选择已配对设备");
                sleep(2_000);
                continue;
            }
            if (host.relayPreferred()) {
                if (!host.hasRelay()) {
                    RemoteState.setOffline("Relay 尚未配置");
                    updateStatus("AirSIM Relay 未配置", "主机没有可共享的云端凭据");
                    sleep(3_000);
                    continue;
                }
                try {
                    relayLoop(host);
                } catch (Exception error) {
                    relayFailure(host, error);
                }
                continue;
            }
            RemoteState.setConnecting("正在连接 " + host.displayName());
            updateStatus("AirSIM 正在连接", host.displayName());
            AirSIMApi api;
            try {
                api = new AirSIMApi(host);
            } catch (Exception invalid) {
                hosts.markError(host.agentId, "配对密钥无效");
                RemoteState.setOffline("配对密钥无效");
                sleep(2_000);
                continue;
            }
            long lastHealth = 0;
            try {
                AirSIMApi.Health health = api.health();
                applyHealth(host, health);
                hosts.updateHealth(host.agentId, health);
                RemoteState.publishHealth(health);
                RemoteState.setOnline(host, "在线 · " + host.addressLine());
                hosts.markOnline(host.agentId, "lan");
                DebugLog.log(this, "gateway", "online lan host=" + host.displayName());
                updateStatus("AirSIM 已连接", host.displayName() + " · 后台待机");
                lastHealth = System.currentTimeMillis();

                JSONObject snapshot = api.status();
                handleSnapshot(host, snapshot);
                long revision = snapshot.optLong("revision", 0);
                lastSms = 0;

                while (running && host.agentId.equals(hosts.activeId())) {
                    long now = System.currentTimeMillis();
                    if (now - lastSms > 30_000) {
                        try {
                            pollSms(api, host);
                        } catch (Exception ignored) {
                            // SMS transport must not tear down call control.
                        }
                        lastSms = now;
                    }
                    if (now - lastHealth > 30_000) {
                        AirSIMApi.Health refreshed = api.health();
                        applyHealth(host, refreshed);
                        hosts.updateHealth(host.agentId, refreshed);
                        RemoteState.publishHealth(refreshed);
                        RemoteState.setOnline(host, "在线 · " + host.addressLine());
                        hosts.markOnline(host.agentId, "lan");
                        lastHealth = now;
                    }
                    long waitStarted = System.currentTimeMillis();
                    long requestedRevision = revision;
                    JSONObject event = api.events(requestedRevision, 20_000);
                    long returnedRevision = event.optLong("revision", revision);
                    revision = returnedRevision;
                    handleSnapshot(host, event);
                    if (returnedRevision == requestedRevision
                            && System.currentTimeMillis() - waitStarted < 250) {
                        // A gateway that returns the same snapshot immediately
                        // must not turn the long poll into a busy loop.
                        sleep(250);
                    }
                    if (RemoteState.active == null) {
                        updateStatus("AirSIM 已连接", host.displayName() + " · 后台待机");
                    } else {
                        updateStatus("AirSIM 通话", RemoteState.active.title());
                    }
                }
            } catch (Exception error) {
                String message = error.getMessage();
                if (message == null || message.isBlank()) {
                    message = error.getClass().getSimpleName();
                }
                hosts.markError(host.agentId, message);
                RemoteState.setOffline(message);
                DebugLog.log(this, "gateway", "offline lan", error);
                updateStatus("AirSIM 连接中断", message);
                if (notifiedCallId != null && !notifiedCallId.isEmpty()) {
                    CallNotifier.clearIncoming(this, notifiedCallId);
                    notifiedCallId = "";
                }
                if (host.hasRelay() && !host.lanPreferred() && RemoteState.active == null) {
                    try {
                        relayLoop(host);
                    } catch (Exception relayError) {
                        relayFailure(host, relayError);
                    }
                    continue;
                }
                sleep(3_000);
            }
        }
    }

    private void relayFailure(RemoteHost host, Exception error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) message = error.getClass().getSimpleName();
        hosts.markError(host.agentId, message);
        RemoteState.setOffline(message);
        DebugLog.log(this, "gateway", "offline relay", error);
        updateStatus("AirSIM Relay 中断", message);
        sleep(3_000);
    }

    private void relayLoop(RemoteHost host) throws Exception {
        RelayApi relay = new RelayApi(host);
        long cursor = 0;
        RemoteState.setRelayOnline(host, "Relay 在线");
        hosts.markOnline(host.agentId, "relay");
        updateStatus("AirSIM Relay 已连接", host.displayName() + " · 公网中继");
        while (running && host.agentId.equals(hosts.activeId())) {
            RelayApi.EventBatch batch = relay.events(cursor);
            cursor = batch.cursor;
            if (batch.events.isEmpty()) {
                sleep(800);
                continue;
            }
            for (JSONObject event : batch.events) {
                if (!running) return;
                handleRelayEvent(host, relay, event);
            }
        }
    }

    private void handleRelayEvent(RemoteHost host, RelayApi relay, JSONObject event) {
        String type = event.optString("event", "");
        if ("incoming_call".equals(type)) {
            long expires = parseInstant(event.optString("expires_at", ""));
            if (expires > 0 && expires < System.currentTimeMillis() - 5_000) return;
            RelayApi.RelayCall call = relay.fromIncomingEvent(event);
            if (call.callUuid.isEmpty()) return;
            RemoteState.publishRelayIncoming(call, "ringing", false);
            DebugLog.log(this, "incoming", "relay ringing number="
                    + DebugLog.mask(call.number));
            if (!call.callId.equals(notifiedCallId)) {
                if (!notifiedCallId.isEmpty()) CallNotifier.clearIncoming(this, notifiedCallId);
                // Managed account enabled: Telecom shows the system
                // incoming UI, so suppress the app's own page.
                // Not enabled (no root yet): app UI is the fallback.
                if (SystemDialer.reportIncoming(this, host,
                        RemoteState.active)) {
                    DebugLog.log(this, "incoming",
                            "incoming UI suppressed relay (system UI owns call)");
                } else {
                    DebugLog.log(this, "incoming",
                            "incoming UI shown relay (app fallback)");
                    CallNotifier.showIncoming(this, host,
                            RemoteState.active);
                }
                notifiedCallId = call.callId;
            }
            updateStatus("AirSIM Relay 来电", call.number);
        } else if ("call_state".equals(type)) {
            String phase = event.optString("phase", "");
            String uuid = event.optString("call_uuid", "").toLowerCase();
            RemoteState.ActiveCall current = RemoteState.active;
            if (current == null || !current.relay || !current.callUuid.equals(uuid)) return;
            if ("ended".equals(phase) || "failed".equals(phase) || "ending".equals(phase)) {
                CallHistoryStore history = new CallHistoryStore(this);
                history.addEnded(current);
                CallNotifier.clearIncoming(this, current.id);
                SystemDialer.clearReported(current.id);
                if (current.id.equals(notifiedCallId)) notifiedCallId = "";
                RemoteState.publishRelayState(uuid, "ended");
                CallAudioService.stop(this);
                updateStatus("AirSIM Relay 已连接", host.displayName() + " · 公网中继");
            } else {
                String state = "ringing".equals(phase) ? "ringing"
                        : "active".equals(phase) ? "active"
                        : "connecting".equals(phase) ? "dialing" : phase;
                RemoteState.publishRelayState(uuid, state);
                updateStatus("AirSIM Relay 通话", current.title());
            }
        } else if ("incoming_sms".equals(type)) {
            JSONArray one = new JSONArray().put(event);
            List<JSONObject> added = messages.mergeIncoming(one);
            for (JSONObject message : added) CallNotifier.showMessage(this, host, message);
        }
    }

    private static long parseInstant(String value) {
        try {
            return java.time.Instant.parse(value).toEpochMilli();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private void handleSnapshot(RemoteHost host, JSONObject snapshot) throws Exception {
        if (snapshot == null) return;
        callHistory.observe(snapshot);
        RemoteState.publish(snapshot);
        RemoteState.ActiveCall active = RemoteState.active;
        if (active == null || active.terminal()) {
            if (!notifiedCallId.isEmpty()) {
                CallNotifier.clearIncoming(this, notifiedCallId);
                SystemDialer.clearReported(notifiedCallId);
                notifiedCallId = "";
            }
            if (CallAudioService.isRunning()) CallAudioService.stop(this);
            return;
        }
        if (active.ringing()) {
            if (!active.id.equals(notifiedCallId)) {
                DebugLog.log(this, "incoming", "lan ringing number="
                        + DebugLog.mask(active.number));
                if (!notifiedCallId.isEmpty()) {
                    CallNotifier.clearIncoming(this, notifiedCallId);
                }
                // Managed account enabled: system incoming UI owns
                // the call; otherwise the app page is the fallback.
                if (SystemDialer.reportIncoming(this, host, active)) {
                    DebugLog.log(this, "incoming",
                            "incoming UI suppressed lan (system UI owns call)");
                } else {
                    DebugLog.log(this, "incoming",
                            "incoming UI shown lan (app fallback)");
                    CallNotifier.showIncoming(this, host, active);
                }
                notifiedCallId = active.id;
            }
        } else if (!notifiedCallId.isEmpty()) {
            CallNotifier.clearIncoming(this, notifiedCallId);
            SystemDialer.clearReported(notifiedCallId);
            notifiedCallId = "";
        }
    }

    private void pollSms(AirSIMApi api, RemoteHost host) throws Exception {
        JSONArray incoming = api.messages();
        if (incoming == null || incoming.length() == 0) return;
        List<JSONObject> added = messages.mergeIncoming(incoming);
        JSONArray ids = new JSONArray();
        for (int index = 0; index < incoming.length(); index++) {
            String id = incoming.optJSONObject(index).optString("delivery_id", "");
            if (!id.isEmpty()) ids.put(id);
        }
        if (!added.isEmpty()) {
            DebugLog.log(this, "sms", "received count=" + added.size());
        }
        for (JSONObject message : added) {
            CallNotifier.showMessage(this, host, message);
        }
        try {
            api.acknowledgeSms(ids);
        } catch (Exception ignored) {
            // Local history keeps the delivery IDs; the next poll deduplicates.
        }
    }

    private static void applyHealth(RemoteHost host, AirSIMApi.Health health) {
        if (health == null) return;
        if (health.deviceName != null && !health.deviceName.isBlank()) host.name = health.deviceName;
        host.manufacturer = health.manufacturer;
        host.model = health.model;
        host.phoneNumber = health.phoneNumber;
        host.lastError = "";
        host.lastSeen = System.currentTimeMillis();
    }

    private android.app.Notification statusNotification(String title, String detail) {
        CallNotifier.ensureChannels(this);
        android.content.Intent open = new android.content.Intent(this, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        android.app.PendingIntent content = android.app.PendingIntent.getActivity(this,
                CallNotifier.STATUS_ID, open,
                android.app.PendingIntent.FLAG_IMMUTABLE
                        | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        return new android.app.Notification.Builder(this, CallNotifier.STATUS_CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(detail)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void updateStatus(String title, String detail) {
        CallNotifier.showStatus(this, title, detail);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
