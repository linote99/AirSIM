package com.airsim.remote;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Reject/hang up from a notification without opening the call UI. */
public final class CallActionReceiver extends BroadcastReceiver {
    public static final String ACTION_REJECT = "com.airsim.remote.action.REJECT";
    public static final String ACTION_HANGUP = "com.airsim.remote.action.HANGUP";
    private static final String ACTION = "com.airsim.remote.CALL_ACTION";
    private static final String EXTRA_HOST = "host_id";
    private static final String EXTRA_CALL = "call_id";
    private static final String EXTRA_ACTION = "action";
    public static final String EXTRA_RELAY_UUID = "relay_call_uuid";
    public static final String EXTRA_RELAY_GENERATION = "relay_generation";
    public static final String EXTRA_RELAY_SECRET = "relay_call_secret";
    public static final String EXTRA_RELAY_MEDIA_URL = "relay_media_url";
    public static final String EXTRA_RELAY_AGENT_ID = "relay_agent_id";
    public static final String EXTRA_RELAY_NUMBER = "relay_number";

    static Intent intent(Context context, String hostId, String callId, String action) {
        return new Intent(context, CallActionReceiver.class)
                .setAction(ACTION)
                .putExtra(EXTRA_HOST, hostId)
                .putExtra(EXTRA_CALL, callId)
                .putExtra(EXTRA_ACTION, action);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        String action = intent.getStringExtra(EXTRA_ACTION);
        if (!ACTION_REJECT.equals(action) && !ACTION_HANGUP.equals(action)) return;
        String hostId = intent.getStringExtra(EXTRA_HOST);
        String callId = intent.getStringExtra(EXTRA_CALL);
        if (callId == null || callId.isEmpty()) {
            RemoteState.ActiveCall active = RemoteState.active;
            callId = active == null ? "" : active.id;
        }
        if (callId.isEmpty()) return;
        PendingResult pending = goAsync();
        String targetHost = hostId;
        String targetCall = callId;
        RemoteState.ActiveCall active = RemoteState.active;
        RelayApi.RelayCall extracted = relayFromExtras(intent);
        boolean relay = extracted != null || (active != null && active.relay);
        final RelayApi.RelayCall relayCall = extracted != null
                ? extracted : relay ? relayCall(active) : null;
        new Thread(() -> {
            try {
                RemoteHost host = findHost(context, targetHost);
                if (host == null) return;
                if (relay) {
                    new RelayApi(host).callAction(relayCall,
                            ACTION_REJECT.equals(action) ? "reject" : "end");
                } else {
                    AirSIMApi api = new AirSIMApi(host);
                    if (ACTION_REJECT.equals(action)) api.reject(targetCall);
                    else api.hangup(targetCall);
                }
                CallNotifier.clearIncoming(context, targetCall);
                if (ACTION_HANGUP.equals(action)) CallAudioService.stop(context);
            } catch (Exception error) {
                android.util.Log.w("AirSIMRemote", "call action failed: "
                        + error.getClass().getSimpleName());
            } finally {
                pending.finish();
            }
        }, "airsim-call-action").start();
    }

    private static RelayApi.RelayCall relayFromExtras(Intent intent) {
        String uuid = intent.getStringExtra(EXTRA_RELAY_UUID);
        String secret = intent.getStringExtra(EXTRA_RELAY_SECRET);
        String mediaURL = intent.getStringExtra(EXTRA_RELAY_MEDIA_URL);
        if (uuid == null || uuid.isEmpty() || secret == null || secret.isEmpty()
                || mediaURL == null || mediaURL.isEmpty()) return null;
        RelayApi.RelayCall call = new RelayApi.RelayCall();
        call.callId = intent.getStringExtra(EXTRA_CALL);
        call.callUuid = uuid;
        call.generation = Math.max(1, intent.getLongExtra(EXTRA_RELAY_GENERATION, 1));
        call.callSecret = secret;
        call.mediaUrl = mediaURL;
        call.agentId = intent.getStringExtra(EXTRA_RELAY_AGENT_ID);
        call.number = intent.getStringExtra(EXTRA_RELAY_NUMBER);
        return call;
    }

    private static RelayApi.RelayCall relayCall(RemoteState.ActiveCall active) {
        RelayApi.RelayCall call = new RelayApi.RelayCall();
        call.callId = active.id;
        call.callUuid = active.callUuid;
        call.generation = active.generation;
        call.callSecret = active.callSecret;
        call.mediaUrl = active.mediaUrl;
        call.agentId = active.agentId;
        call.number = active.number;
        call.direction = active.direction;
        return call;
    }

    private static RemoteHost findHost(Context context, String hostId) {
        HostStore store = new HostStore(context);
        RemoteHost host = store.active();
        if (host == null || hostId == null || hostId.isEmpty()
                || hostId.equals(host.agentId)) return host;
        for (RemoteHost item : store.hosts()) {
            if (hostId.equals(item.agentId)) return item;
        }
        return null;
    }
}
