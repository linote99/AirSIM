package com.airsim.remote;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.widget.Toast;

import java.util.UUID;

/**
 * One system-dialer call bridged to the paired gateway. Control goes
 * through the existing AirSIMApi (LAN) / RelayApi paths and audio
 * through CallAudioService (8582 PCM), exactly like the in-app call
 * screen; this class only mirrors gateway state into Telecom
 * Connection state and forwards system UI actions (answer, reject,
 * disconnect, hold, DTMF, audio route) back to the gateway.
 *
 * State sync polls RemoteState, which RemoteConnectionService keeps
 * fresh from the gateway long-poll / Relay events, so no extra
 * gateway traffic or protocol change is needed.
 */
public final class AirSIMConnection extends Connection {
    private final Context context;
    private final RemoteHost host;
    private final boolean incoming;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String number;
    private String callId;
    private RelayApi.RelayCall relayCall;
    private boolean sawGatewayCall;
    private boolean dialSucceeded;
    private boolean audioStarted;
    private boolean finished;
    private boolean heldBySystem;
    private long startedAt;
    private long nullSince;
    private boolean answerRequested;
    /** v50: remote hangup could leave the system UI in-call
     *  forever -- the connection only learned about the end from
     *  RemoteState, whose 20 s long-poll can stall (or flap
     *  active/null, resetting the 4 s grace every other poll).
     *  Track transitions and add two independent end signals:
     *  a direct gateway status check and PCM session teardown. */
    private String lastGatewayState = "";
    private long lastDirectCheckAt;
    private boolean directCheckRunning;
    private long audioStoppedSince;
    /** v46: only the first incoming Connection owns the gateway
     *  call. A duplicate (LAN+Relay double report) must never send
     *  reject/hangup to the gateway when the system dismisses it. */
    private static volatile AirSIMConnection primaryIncoming;
    private boolean duplicateIncoming;

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            if (finished) return;
            try {
                syncFromGateway();
            } catch (Throwable error) {
                // A poll exception must not kill the process (v44).
                DebugLog.logCrash(context, Thread.currentThread(), error);
            }
            if (!finished) handler.postDelayed(this, 600);
        }
    };

    public AirSIMConnection(Context context, RemoteHost host, String number,
                            boolean incoming, String callId,
                            RelayApi.RelayCall relayCall) {
        this.context = context.getApplicationContext();
        this.host = host;
        this.number = number == null ? "" : number.trim();
        this.incoming = incoming;
        this.callId = callId == null ? "" : callId;
        this.relayCall = relayCall;
        this.sawGatewayCall = incoming;
        if (!this.number.isEmpty()) {
            Uri address = Uri.fromParts(PhoneAccount.SCHEME_TEL, this.number, null);
            setAddress(address, android.telecom.TelecomManager.PRESENTATION_ALLOWED);
            setCallerDisplayName(this.number, android.telecom.TelecomManager.PRESENTATION_ALLOWED);
        }
        setAudioModeIsVoip(true);
        // Managed account (v40): the system in-call UI owns the
        // call; no PROPERTY_SELF_MANAGED.
        setConnectionCapabilities(CAPABILITY_MUTE
                | CAPABILITY_SUPPORT_HOLD | CAPABILITY_HOLD);
    }

    /** Outgoing: place the gateway call, then mirror its state.
     *  {@code systemUi} (li's specified behaviour): the system
     *  in-call UI owns the call and the app opens NO call screen of
     *  its own; only an ongoing notification (hang-up fallback) is
     *  posted, which is also the control surface if an OEM dialer
     *  fails to render the managed call. */
    public void startOutgoing(boolean systemUi) {
        startedAt = System.currentTimeMillis();
        DebugLog.log(context, "telecom", "startOutgoing systemUi=" + systemUi
                + " number=" + DebugLog.mask(number));
        try {
            setDialing();
        } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
        DebugLog.log(context, "telecom", "startOutgoing setDialing done");
        CallAudioService.prewarm(context);
        if (systemUi) {
            try {
                CallNotifier.showDialing(context, host, number);
            } catch (Throwable error) {
                DebugLog.logCrash(context, Thread.currentThread(), error);
            }
            DebugLog.log(context, "telecom", "startOutgoing notification done");
        } else {
            try {
                context.startActivity(new android.content.Intent(
                        context, CallActivity.class)
                        .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                        .putExtra(CallActivity.EXTRA_NUMBER, number)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException ignored) {
                // Background-start limits; the audio notification
                // still leads back to the call screen.
            }
        }
        RemoteConnectionService.start(context);
        DebugLog.log(context, "telecom", "startOutgoing poll service started");
        handler.post(pollTask);
        String operationId = UUID.randomUUID().toString().toLowerCase();
        boolean relay = shouldUseRelay(host);
        String simAccount = SimSlots.selectedSim(context, host.agentId);
        new Thread(() -> {
            String error = "";
            RelayApi.RelayCall dialed = null;
            try {
                if (relay) {
                    dialed = new RelayApi(host).dial(host.agentId, number, simAccount);
                } else {
                    new AirSIMApi(host).dial(number, operationId, simAccount);
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "拨号失败" : failure.getMessage();
            }
            String finalError = error;
            RelayApi.RelayCall finalDialed = dialed;
            DebugLog.log(context, "telecom", "gateway dial returned error="
                    + (!error.isEmpty()));
            handler.post(() -> {
              try {
                if (finished) return;
                if (!finalError.isEmpty()) {
                    Toast.makeText(context, finalError, Toast.LENGTH_LONG).show();
                    finish(new DisconnectCause(DisconnectCause.ERROR, finalError));
                    return;
                }
                dialSucceeded = true;
                if (finalDialed != null) {
                    relayCall = finalDialed;
                    callId = finalDialed.callId == null ? "" : finalDialed.callId;
                    RemoteState.publishRelayOutgoing(finalDialed, "dialing");
                }
              } catch (Throwable error2) {
                DebugLog.logCrash(context, Thread.currentThread(), error2);
              }
            });
        }, "airsim-system-dial").start();
    }

    /** Incoming: the gateway call is already ringing. */
    public void startIncoming() {
        startedAt = System.currentTimeMillis();
        DebugLog.log(context, "telecom", "incoming created number="
                + DebugLog.mask(number) + " callIdEmpty=" + callId.isEmpty()
                + " relay=" + (relayCall != null));
        synchronized (AirSIMConnection.class) {
            if (primaryIncoming != null && !primaryIncoming.finished) {
                duplicateIncoming = true;
            } else {
                primaryIncoming = this;
            }
        }
        if (duplicateIncoming) {
            DebugLog.log(context, "telecom",
                    "duplicate incoming connection dismissed locally");
            finish(new DisconnectCause(DisconnectCause.LOCAL));
            return;
        }
        setRinging();
        CallAudioService.prewarm(context);
        RemoteConnectionService.start(context);
        handler.post(pollTask);
    }

    // -- System UI actions -------------------------------------------------

    @Override public void onAnswer() {
        DebugLog.log(context, "telecom", "onAnswer called state=" + getState());
        answerRequested = true;
        CallAudioService.prewarm(context);
        try { setActive(); } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
        sendGatewayAction("answer");
        // Audio must not wait for the next gateway snapshot: if the
        // gateway already reports active, start now; otherwise the
        // poll starts it when the state flips.
        RemoteState.ActiveCall active = RemoteState.active;
        if (active != null && matches(active) && active.active()) {
            startAudioIfPossible(active);
        }
    }

    @Override public void onReject() {
        DebugLog.log(context, "telecom", "onReject called state=" + getState()
                + " duplicate=" + duplicateIncoming);
        if (!duplicateIncoming) sendGatewayAction("reject");
        finish(new DisconnectCause(DisconnectCause.REJECTED));
    }

    @Override public void onDisconnect() {
        DebugLog.log(context, "telecom", "onDisconnect called state=" + getState()
                + " duplicate=" + duplicateIncoming);
        if (!duplicateIncoming) sendGatewayAction("end");
        finish(new DisconnectCause(DisconnectCause.LOCAL));
    }

    @Override public void onAbort() {
        DebugLog.log(context, "telecom", "onAbort called state=" + getState()
                + " duplicate=" + duplicateIncoming);
        if (!duplicateIncoming) sendGatewayAction("end");
        finish(new DisconnectCause(DisconnectCause.LOCAL));
    }

    @Override public void onHold() {
        heldBySystem = true;
        try {
            CallAudioService.setMuted(true);
            setOnHold();
        } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
    }

    @Override public void onUnhold() {
        heldBySystem = false;
        try {
            CallAudioService.setMuted(false);
            setActive();
        } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
    }

    @Override public void onPlayDtmfTone(char digit) {
        String value = String.valueOf(digit);
        // v47: DTMF failures were swallowed with no log, and the
        // gateway call id can change on answer -- adopt the
        // gateway's current id (same as APP-page DTMF, which reads
        // the live call) and log every outcome.
        RemoteState.ActiveCall active = RemoteState.active;
        String targetId = callId;
        RelayApi.RelayCall relay = relayCall;
        if (active != null && matches(active)) {
            if (!active.id.isEmpty()) targetId = active.id;
            if (active.relay && relay == null) relay = relayCallOf(active);
        }
        RelayApi.RelayCall finalRelay = relay;
        String finalTargetId = targetId;
        DebugLog.log(context, "telecom", "onPlayDtmfTone digit=" + value
                + " relay=" + (finalRelay != null)
                + " state=" + getState());
        new Thread(() -> {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    if (finalRelay != null) {
                        String agentId = finalRelay.agentId == null
                                || finalRelay.agentId.isEmpty()
                                ? host.agentId : finalRelay.agentId;
                        new RelayApi(host).dtmf(agentId, finalRelay, value);
                    } else {
                        new AirSIMApi(host).dtmf(finalTargetId, value);
                    }
                    DebugLog.log(context, "telecom", "dtmf sent digit="
                            + value + " attempt=" + attempt);
                    return;
                } catch (Exception failure) {
                    DebugLog.log(context, "telecom", "dtmf failed digit="
                            + value + " attempt=" + attempt, failure);
                    if (attempt < 2) {
                        try { Thread.sleep(500); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
        }, "airsim-system-dtmf").start();
    }

    @Override public void onStopDtmfTone() {
        DebugLog.log(context, "telecom", "onStopDtmfTone");
    }

    /**
     * System audio routing (earpiece / speaker / wired / Bluetooth)
     * and mute, applied to the existing PCM session.
     * CallAudioSession owns MODE_IN_COMMUNICATION for the PCM
     * path; Telecom reports route/mute changes from the system
     * in-call UI, Bluetooth headsets and watches here.
     */
    @Override public void onCallAudioStateChanged(CallAudioState state) {
        if (state == null || finished) return;
        try {
            applyCallAudioState(state);
        } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
    }

    private void applyCallAudioState(CallAudioState state) {
        int route = state.getRoute();
        DebugLog.log(context, "audio", "callAudioState route=" + route
                + " muted=" + state.isMuted() + " held=" + heldBySystem
                + " audioStarted=" + audioStarted
                + " serviceMuted=" + CallAudioService.isMuted());
        CallAudioService.setSpeaker(route == CallAudioState.ROUTE_SPEAKER);
        applyBluetoothRoute(route == CallAudioState.ROUTE_BLUETOOTH);
        // v47: Telecom can report muted=true in the initial audio
        // state before the call is answered / audio started.
        // Propagating that silenced the uplink for the whole call
        // (caller heard nothing) and also muted the gateway.
        // Only honour mute once audio is actually running; a real
        // user mute tap after that still applies.
        if (state.isMuted() && !audioStarted && !heldBySystem) {
            DebugLog.log(context, "audio",
                    "initial muted=true ignored before audio start");
            return;
        }
        boolean muted = state.isMuted() || heldBySystem;
        if (muted != CallAudioService.isMuted()) {
            // v48: log every post-start mute flip with its source
            // state -- field log showed Telecom flipping muted=true
            // mid-call (18:53:16) without a user tap we can see;
            // if it recurs, this line timestamps it against the
            // uplink windowPeak log.
            DebugLog.log(context, "audio", "mute flip to " + muted
                    + " telecomMuted=" + state.isMuted()
                    + " held=" + heldBySystem
                    + " micForeground=" + CallAudioService.micForeground());
        }
        if (!muted) {
            // Telecom/InCall may leave the global mic mute on;
            // VOICE_COMMUNICATION capture then reads silence.
            AudioManager audio = (AudioManager) context
                    .getSystemService(Context.AUDIO_SERVICE);
            if (audio != null && audio.isMicrophoneMute()) {
                DebugLog.log(context, "audio",
                        "clearing global microphone mute");
                try { audio.setMicrophoneMute(false); }
                catch (RuntimeException ignored) {}
            }
        }
        if (muted != CallAudioService.isMuted()) {
            CallAudioService.setMuted(muted);
            if (relayCall == null) {
                new Thread(() -> {
                    try {
                        new AirSIMApi(host).setMuted(muted);
                    } catch (Exception ignored) {}
                }, "airsim-system-mute").start();
            }
        }
    }

    private void applyBluetoothRoute(boolean bluetooth) {
        AudioManager audio = (AudioManager) context
                .getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                if (bluetooth) {
                    for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
                        if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                            audio.setCommunicationDevice(device);
                            break;
                        }
                    }
                } else {
                    audio.clearCommunicationDevice();
                }
            } else if (bluetooth) {
                audio.startBluetoothSco();
                audio.setBluetoothScoOn(true);
            } else {
                audio.setBluetoothScoOn(false);
                audio.stopBluetoothSco();
            }
        } catch (RuntimeException ignored) {
            // Routing is best-effort; the PCM session keeps running on
            // whatever device the OS picked.
        }
    }

    // -- Gateway state mirroring ------------------------------------------

    private void syncFromGateway() {
        RemoteState.ActiveCall active = RemoteState.active;
        if (active != null && !matches(active)) {
            DebugLog.log(context, "telecom", "snapshot id mismatch state="
                    + active.state + " direction=" + active.direction);
            active = null;
        }
        String seenState = active == null ? "none" : active.state;
        if (!seenState.equals(lastGatewayState)) {
            DebugLog.log(context, "telecom", "gateway state "
                    + lastGatewayState + " -> " + seenState
                    + " connState=" + getState());
            lastGatewayState = seenState;
        }
        // v50 end signal 2: PCM session torn down (gateway closed
        // the media link / RemoteConnectionService stopped audio
        // on an ended snapshot) while we still show in-call.
        if (audioStarted && !CallAudioService.isRunning()) {
            if (audioStoppedSince == 0) {
                audioStoppedSince = System.currentTimeMillis();
                DebugLog.log(context, "telecom",
                        "audio session stopped while connState=" + getState());
            } else if (System.currentTimeMillis() - audioStoppedSince > 3_000
                    && (active == null || active.terminal())) {
                finish(new DisconnectCause(DisconnectCause.REMOTE),
                        "audio-ended");
                return;
            }
        } else {
            audioStoppedSince = 0;
        }
        if (active == null) {
            if (sawGatewayCall) {
                // v45: gateway snapshots can drop the active call
                // briefly during answer/hangup transitions (and the
                // call id can change when answered). Finishing on
                // the first empty snapshot killed the system call
                // before it connected. Require 4 s of continuous
                // absence before declaring the call over.
                if (nullSince == 0) {
                    nullSince = System.currentTimeMillis();
                    DebugLog.log(context, "telecom",
                            "gateway snapshot empty, grace started");
                }
                if (System.currentTimeMillis() - nullSince > 4_000) {
                    finish(new DisconnectCause(incoming && getState() == STATE_RINGING
                            ? DisconnectCause.MISSED : DisconnectCause.REMOTE),
                            "snapshot-empty-grace");
                }
            } else if (System.currentTimeMillis() - startedAt > 90_000) {
                // Dial accepted but the gateway never reported a call.
                finish(new DisconnectCause(DisconnectCause.ERROR, "网关未确认通话"),
                        "gateway-never-confirmed");
            }
            return;
        }
        nullSince = 0;
        // v50 end signal 1: don't trust the long-poll alone while
        // in-call -- if it stalls, RemoteState keeps showing
        // "active" after the remote side hung up. Direct-check
        // the gateway every 3 s (LAN only).
        if (sawGatewayCall && !active.relay
                && (active.active() || getState() == STATE_ACTIVE)) {
            directGatewayCheck();
        }
        if (!sawGatewayCall) {
            DebugLog.log(context, "telecom", "gateway call seen state="
                    + active.state + " direction=" + active.direction);
        }
        sawGatewayCall = true;
        if (!active.id.isEmpty() && !active.id.equals(callId)) {
            // Adopt the gateway's current id (it can change when
            // the call is answered), like CallActivity does.
            DebugLog.log(context, "telecom", "adopting gateway call id");
            callId = active.id;
        }
        if (active.relay && relayCall == null) relayCall = relayCallOf(active);
        if (active.terminal()) {
            finish(new DisconnectCause(DisconnectCause.REMOTE),
                    "gateway-terminal-" + active.state);
        } else if (active.ringing()) {
            if (incoming && getState() != STATE_ACTIVE && !answerRequested) setRinging();
            // Answer tapped but gateway still ringing: keep polling;
            // sendGatewayAction retries until it flips or fails.
        } else if (active.dialing()) {
            if (getState() != STATE_ACTIVE) setDialing();
        } else if ("held".equals(active.state)) {
            if (!heldBySystem) setOnHold();
            startAudioIfPossible(active);
        } else if (active.active()) {
            if (!heldBySystem && getState() != STATE_ACTIVE) {
                setActive();
                DebugLog.log(context, "telecom", "state active, audioStarted="
                        + audioStarted);
            }
            startAudioIfPossible(active);
        }
    }

    /** v50: direct LAN status probe, bypassing the possibly
     *  stalled RemoteState long-poll. Only finishes the call when
     *  the gateway itself says no active call (or ended/failed)
     *  for our call id -- a different live call is left alone. */
    private void directGatewayCheck() {
        long now = System.currentTimeMillis();
        if (directCheckRunning || now - lastDirectCheckAt < 3_000) return;
        lastDirectCheckAt = now;
        directCheckRunning = true;
        String ourId = callId;
        new Thread(() -> {
            try {
                org.json.JSONObject snapshot = new AirSIMApi(host).status();
                org.json.JSONObject raw = snapshot == null
                        ? null : snapshot.optJSONObject("active");
                String state = raw == null ? "" : raw.optString("state");
                String id = raw == null ? "" : raw.optString("id");
                boolean ended = raw == null || "ended".equals(state)
                        || "failed".equals(state);
                boolean ours = ourId.isEmpty() || id.isEmpty()
                        || ourId.equals(id);
                if (ended && ours) {
                    DebugLog.log(context, "telecom",
                            "direct check: gateway call ended state="
                                    + (raw == null ? "none" : state));
                    handler.post(() -> finish(
                            new DisconnectCause(DisconnectCause.REMOTE),
                            "direct-check-ended"));
                } else if (!state.equals(lastGatewayState)) {
                    DebugLog.log(context, "telecom",
                            "direct check: gateway state=" + state
                                    + " ours=" + ours);
                }
            } catch (Exception failure) {
                DebugLog.log(context, "telecom",
                        "direct check failed", failure);
            } finally {
                directCheckRunning = false;
            }
        }, "airsim-direct-check").start();
    }

    private boolean matches(RemoteState.ActiveCall active) {
        if (!callId.isEmpty() && callId.equals(active.id)) return true;
        if (incoming && "incoming".equals(active.direction)
                && (active.ringing() || active.active())) {
            // Same incoming call even if the gateway id changed.
            return number.isEmpty() || active.number.isEmpty()
                    || number.equals(active.number);
        }
        if (relayCall != null && relayCall.callUuid != null
                && !relayCall.callUuid.isEmpty()) {
            return active.relay && relayCall.callUuid.equals(active.callUuid);
        }
        // LAN outgoing before the first snapshot: adopt the gateway's
        // outgoing/dialing call for this number.
        return !incoming && ("outgoing".equals(active.direction) || active.dialing());
    }

    private void startAudioIfPossible(RemoteState.ActiveCall active) {
        if (audioStarted || finished) return;
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, "未授权麦克风，无法双向语音",
                    Toast.LENGTH_LONG).show();
            audioStarted = true; // do not toast on every poll
            return;
        }
        audioStarted = true;
        DebugLog.log(context, "telecom", "starting audio relay=" + active.relay);
        try {
        if (active.relay) {
            if (relayCall == null) relayCall = relayCallOf(active);
            CallAudioService.startRelay(context, host.agentId, active.id, relayCall);
        } else {
            CallAudioService.start(context, host.agentId, active.id);
        }
        } catch (Throwable error) {
            DebugLog.logCrash(context, Thread.currentThread(), error);
        }
    }

    private void sendGatewayAction(String action) {
        if (!"answer".equals(action)) {
            // v47: hangup/reject must target the gateway's current
            // call id too -- a stale id (changed on answer) made
            // system-UI hangup a no-op at the gateway while the
            // system call disappeared locally.
            RemoteState.ActiveCall current = RemoteState.active;
            if (current != null && matches(current)
                    && !current.id.isEmpty()
                    && !current.id.equals(callId)) {
                DebugLog.log(context, "telecom", action
                        + " adopting gateway current call id");
                callId = current.id;
                if (current.relay) relayCall = relayCallOf(current);
            }
        }
        if ("answer".equals(action)) {
            // v46: adopt the gateway's current ringing call id --
            // ours may be stale (double report / id change), which
            // made answer fail with "no such ringing call".
            RemoteState.ActiveCall ringing = RemoteState.active;
            if (ringing != null && "incoming".equals(ringing.direction)
                    && ringing.ringing() && !ringing.id.isEmpty()
                    && !ringing.id.equals(callId)) {
                DebugLog.log(context, "telecom",
                        "answer adopting gateway ringing call id");
                callId = ringing.id;
                if (ringing.relay) relayCall = relayCallOf(ringing);
            }
        }
        String target = callId;
        RelayApi.RelayCall relay = relayCall;
        RemoteState.ActiveCall active = RemoteState.active;
        if (relay == null && active != null && active.relay && matches(active)) {
            relay = relayCallOf(active);
        }
        RelayApi.RelayCall finalRelay = relay;
        new Thread(() -> {
            int attempts = "answer".equals(action) ? 3 : 4;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    if (finalRelay != null) {
                        new RelayApi(host).callAction(finalRelay, action);
                    } else {
                        AirSIMApi api = new AirSIMApi(host);
                        String id = callId;
                        if (id == null || id.isEmpty()) id = target;
                        if (id == null || id.isEmpty()) {
                            RemoteState.ActiveCall current = RemoteState.active;
                            if (current != null) id = current.id;
                        }
                        switch (action) {
                            case "answer" -> api.answer(id);
                            case "reject" -> api.reject(id);
                            default -> api.hangup(id);
                        }
                    }
                    DebugLog.log(context, "telecom", "gateway action " + action
                            + " returned ok attempt=" + attempt);
                    if (!"answer".equals(action)) {
                        confirmGatewayEnded(action, finalRelay);
                    }
                    return;
                } catch (Exception failure) {
                    DebugLog.log(context, "telecom", "gateway action " + action
                            + " failed attempt=" + attempt, failure);
                    if (attempt < attempts) {
                        try { Thread.sleep(800); } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
            if ("answer".equals(action) && !finished) {
                handler.post(() -> Toast.makeText(context,
                        "网关接听失败，请重试", Toast.LENGTH_LONG).show());
            }
        }, "airsim-system-action").start();
    }

    /** v47: after a system-UI hangup/reject, verify the gateway
     *  call actually ends; if RemoteState still shows it active
     *  after a grace period, resend hangup with the then-current
     *  id. Runs on the action thread. */
    private void confirmGatewayEnded(String action,
                                     RelayApi.RelayCall relay) {
        for (int round = 1; round <= 3; round++) {
            try { Thread.sleep(2_000); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            RemoteState.ActiveCall current = RemoteState.active;
            if (current == null || current.terminal()
                    || !matches(current)) {
                DebugLog.log(context, "telecom", "gateway end confirmed"
                        + " action=" + action + " round=" + round);
                return;
            }
            DebugLog.log(context, "telecom", "gateway call still "
                    + current.state + " after " + action
                    + ", resending hangup round=" + round);
            try {
                if (relay != null || current.relay) {
                    RelayApi.RelayCall target = relay != null
                            ? relay : relayCallOf(current);
                    new RelayApi(host).callAction(target, "end");
                } else {
                    new AirSIMApi(host).hangup(current.id);
                }
            } catch (Exception failure) {
                DebugLog.log(context, "telecom",
                        "gateway hangup resend failed round=" + round,
                        failure);
            }
        }
        RemoteState.ActiveCall current = RemoteState.active;
        DebugLog.log(context, "telecom", "gateway end NOT confirmed action="
                + action + " state="
                + (current == null ? "none" : current.state));
    }

    private void finish(DisconnectCause cause) {
        finish(cause, "local");
    }

    private void finish(DisconnectCause cause, String reason) {
        if (finished) return;
        finished = true;
        DebugLog.log(context, "telecom", "finish reason=" + reason
                + " lastGatewayState=" + lastGatewayState);
        handler.removeCallbacks(pollTask);
        synchronized (AirSIMConnection.class) {
            if (primaryIncoming == this) primaryIncoming = null;
        }
        if (!duplicateIncoming) {
            try { SystemDialer.clearReported(callId); } catch (Throwable ignored) {}
            try { CallNotifier.clearIncoming(context, callId); } catch (Throwable ignored) {}
            try { CallNotifier.clearDialing(context); } catch (Throwable ignored) {}
        }
        DebugLog.log(context, "telecom", "finish audioStarted=" + audioStarted
                + " state=" + getState());
        if (!duplicateIncoming) {
            try { CallAudioService.stop(context); } catch (Throwable ignored) {}
            audioStarted = false;
        }
        // Telecom may already have destroyed this connection; a
        // state call after destroy must not crash the process.
        try { setDisconnected(cause); } catch (Throwable error) {
            DebugLog.log(context, "telecom", "setDisconnected failed", error);
        }
        try { destroy(); } catch (Throwable error) {
            DebugLog.log(context, "telecom", "destroy failed", error);
        }
        DebugLog.log(context, "telecom", "connection finished cause="
                + (cause == null ? -1 : cause.getCode()));
    }

    private static RelayApi.RelayCall relayCallOf(RemoteState.ActiveCall active) {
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

    /** Same transport choice as MainActivity.startDial. */
    private static boolean shouldUseRelay(RemoteHost host) {
        if (host == null || !host.hasRelay()) return false;
        if (host.relayPreferred()) return true;
        if (host.lanPreferred()) return false;
        return RemoteState.connection != RemoteState.Connection.ONLINE
                || "relay".equals(RemoteState.transport);
    }
}
