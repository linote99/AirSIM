package com.airsim.remote;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

/** Full-screen remote call surface and audio lifecycle owner. */
public final class CallActivity extends Activity {
    public static final String EXTRA_HOST_ID = "host_id";
    public static final String EXTRA_CALL_ID = "call_id";
    public static final String EXTRA_ACTION = "action";
    public static final String EXTRA_OPERATION_ID = "operation_id";
    public static final String EXTRA_NUMBER = "number";
    public static final String EXTRA_RELAY_UUID = "relay_call_uuid";
    public static final String EXTRA_RELAY_GENERATION = "relay_generation";
    public static final String EXTRA_RELAY_SECRET = "relay_call_secret";
    public static final String EXTRA_RELAY_MEDIA_URL = "relay_media_url";
    public static final String EXTRA_RELAY_AGENT_ID = "relay_agent_id";
    public static final String ACTION_ANSWER = "answer";
    public static final String ACTION_REJECT = "reject";
    private static final int REQUEST_AUDIO = 301;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean polling = new AtomicBoolean();
    private final Runnable timerTask = new Runnable() {
        @Override public void run() {
            updateTimer();
            handler.postDelayed(this, 1_000);
        }
    };
    private RemoteHost host;
    private String callId;
    private String pendingAction;
    private String fallbackNumber = "";
    private volatile boolean running;
    private Thread pollThread;
    private TextView phaseTitle;
    private TextView phaseDetail;
    private View statusDot;
    private TextView numberView;
    private TextView timerView;
    private TextView audioStatus;
    private LinearLayout incomingActions;
    private LinearLayout activeActions;
    private LinearLayout callControls;
    private LinearLayout keypad;
    private TextView muteButton;
    private TextView speakerButton;
    private TextView hangupButton;
    private long activeSince;
    private boolean audioStarted;
    private boolean ending;
    private boolean sawActive;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String hostId = getIntent().getStringExtra(EXTRA_HOST_ID);
        callId = getIntent().getStringExtra(EXTRA_CALL_ID);
        if (callId == null) callId = "";
        fallbackNumber = getIntent().getStringExtra(EXTRA_NUMBER);
        if (fallbackNumber == null) fallbackNumber = "";
        pendingAction = getIntent().getStringExtra(EXTRA_ACTION);
        host = findHost(hostId);
        if (host == null) {
            finish();
            return;
        }
        String relayUuid = getIntent().getStringExtra(EXTRA_RELAY_UUID);
        String relaySecret = getIntent().getStringExtra(EXTRA_RELAY_SECRET);
        String relayMediaURL = getIntent().getStringExtra(EXTRA_RELAY_MEDIA_URL);
        if (relayUuid != null && !relayUuid.isEmpty()
                && relaySecret != null && !relaySecret.isEmpty()
                && relayMediaURL != null && !relayMediaURL.isEmpty()) {
            RelayApi.RelayCall relay = new RelayApi.RelayCall();
            relay.callId = callId;
            relay.callUuid = relayUuid;
            relay.generation = Math.max(1,
                    getIntent().getLongExtra(EXTRA_RELAY_GENERATION, 1));
            relay.callSecret = relaySecret;
            relay.mediaUrl = relayMediaURL;
            relay.agentId = getIntent().getStringExtra(EXTRA_RELAY_AGENT_ID);
            relay.number = fallbackNumber;
            RemoteState.publishRelayIncoming(relay, "ringing", false);
            RemoteConnectionService.start(this);
        }
        setContentView(buildPage());
        Ui.applySystemBarTheme(this);
        running = true;
        if (RemoteState.active != null) update(new JSONObject());
        if (ACTION_REJECT.equals(pendingAction)) {
            reject();
        } else if (ACTION_ANSWER.equals(pendingAction)) {
            answer();
        }
        startPolling();
        handler.post(timerTask);
    }

    private View buildPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applySystemBars(this, root);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), Ui.dp(this, 10));
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        phaseTitle = Ui.label(this, "AirSIM 通话", 17, Ui.MUTED, Gravity.CENTER);
        content.addView(phaseTitle);
        numberView = Ui.label(this, fallbackNumber.isEmpty() ? "正在获取通话…" : fallbackNumber,
                34, Ui.TEXT, Gravity.CENTER);
        numberView.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(numberView, Ui.top(this, 10));
        phaseDetail = Ui.label(this, "", 14, Ui.MUTED, Gravity.CENTER);
        LinearLayout statusRow = Ui.row(this);
        statusRow.setGravity(Gravity.CENTER);
        statusDot = Ui.statusDot(this, Ui.MUTED, 10);
        statusRow.addView(statusDot);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailParams.leftMargin = Ui.dp(this, 8);
        statusRow.addView(phaseDetail, detailParams);
        content.addView(statusRow, Ui.top(this, 8));
        timerView = Ui.label(this, "", 16, Ui.ACCENT, Gravity.CENTER);
        content.addView(timerView, Ui.top(this, 9));
        audioStatus = Ui.label(this, "", 12, Ui.MUTED, Gravity.CENTER);
        content.addView(audioStatus, Ui.top(this, 6));

        LinearLayout spacer = new LinearLayout(this);
        content.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        keypad = buildKeypad();
        keypad.setVisibility(View.VISIBLE);
        content.addView(keypad, Ui.top(this, 8));

        incomingActions = Ui.row(this);
        incomingActions.setGravity(Gravity.CENTER);
        TextView answer = Ui.roundButton(this, "接听", Ui.CALL_ANSWER, 72);
        answer.setOnClickListener(ignored -> answer());
        incomingActions.addView(answer);
        TextView reject = Ui.roundButton(this, "拒接", Ui.CALL_HANGUP, 72);
        reject.setOnClickListener(ignored -> reject());
        LinearLayout.LayoutParams rejectParams =
                (LinearLayout.LayoutParams) reject.getLayoutParams();
        rejectParams.leftMargin = Ui.dp(this, 28);
        content.addView(incomingActions, Ui.top(this, 16));

        activeActions = new LinearLayout(this);
        activeActions.setOrientation(LinearLayout.VERTICAL);
        activeActions.setGravity(Gravity.CENTER_HORIZONTAL);
        activeActions.setVisibility(View.GONE);

        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER);
        callControls = controls;
        muteButton = Ui.secondaryButton(this, "静音");
        muteButton.setOnClickListener(ignored -> toggleMute());
        controls.addView(muteButton, new LinearLayout.LayoutParams(
                Ui.dp(this, 104), ViewGroup.LayoutParams.WRAP_CONTENT));
        speakerButton = Ui.secondaryButton(this, "扬声器");
        speakerButton.setOnClickListener(ignored -> toggleSpeaker());
        LinearLayout.LayoutParams speakerParams = new LinearLayout.LayoutParams(
                Ui.dp(this, 104), ViewGroup.LayoutParams.WRAP_CONTENT);
        speakerParams.leftMargin = Ui.dp(this, 10);
        controls.addView(speakerButton, speakerParams);
        activeActions.addView(controls);

        hangupButton = Ui.roundButton(this, "挂断", Ui.CALL_HANGUP, 72);
        hangupButton.setOnClickListener(ignored -> hangup());
        LinearLayout.LayoutParams hangupParams =
                (LinearLayout.LayoutParams) hangupButton.getLayoutParams();
        hangupParams.topMargin = Ui.dp(this, 12);
        activeActions.addView(hangupButton, hangupParams);
        content.addView(activeActions, Ui.top(this, 12));
        return root;
    }

    private LinearLayout buildKeypad() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER);
        String[][] keys = {{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"*", "0", "#"}};
        for (String[] row : keys) {
            LinearLayout line = Ui.row(this);
            line.setGravity(Gravity.CENTER);
            for (String key : row) {
                View button = Ui.padButton(this, key, 72);
                button.setOnClickListener(ignored -> sendDtmf(key));
                LinearLayout.LayoutParams params =
                        (LinearLayout.LayoutParams) button.getLayoutParams();
                params.leftMargin = Ui.dp(this, 8);
                params.rightMargin = Ui.dp(this, 8);
                params.topMargin = Ui.dp(this, 10);
                line.addView(button, params);
            }
            grid.addView(line);
        }
        return grid;
    }

    private void startPolling() {
        RemoteState.ActiveCall current = RemoteState.active;
        if (host.relayPreferred() || "relay".equals(RemoteState.transport)
                || (current != null && current.relay)) {
            pollThread = new Thread(() -> {
                while (running) {
                    runOnUiThread(() -> update(new JSONObject()));
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }, "airsim-relay-call-state");
            pollThread.start();
            return;
        }
        pollThread = new Thread(() -> {
            AirSIMApi api;
            try {
                api = new AirSIMApi(host);
            } catch (Exception invalid) {
                runOnUiThread(() -> {
                    phaseDetail.setText("配对密钥无效");
                    toast("配对密钥无效，请重新配对");
                    finish();
                });
                return;
            }
            while (running) {
                try {
                    JSONObject snapshot = api.status();
                    RemoteState.publish(snapshot);
                    runOnUiThread(() -> update(snapshot));
                    if (!running) break;
                } catch (Exception error) {
                    String message = error.getMessage() == null
                            ? "无法连接已配对设备" : error.getMessage();
                    runOnUiThread(() -> {
                        phaseDetail.setText(message);
                        audioStatus.setText("控制链路中断");
                    });
                }
                try {
                    Thread.sleep(1_000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }, "airsim-call-poll");
        pollThread.start();
    }

    private void update(JSONObject snapshot) {
        RemoteState.ActiveCall active = RemoteState.active;
        if (active == null) {
            if (sawActive && !ending) {
                endAndFinish();
                return;
            }
            if (!ending) {
                phaseTitle.setText("正在呼叫");
                phaseDetail.setText("等待已配对设备确认");
                setStatusDot(Ui.STATUS_AMBER);
                incomingActions.setVisibility(View.GONE);
                activeActions.setVisibility(View.VISIBLE);
                callControls.setVisibility(View.GONE);
                hangupButton.setText("取消");
            }
            return;
        }
        sawActive = true;
        if (callId.isEmpty() || !callId.equals(active.id)) {
            if (callId.isEmpty() || active.ringing() || active.dialing()) callId = active.id;
        }
        numberView.setText(active.title());
        if (active.ringing()) {
            phaseTitle.setText("AirSIM 远程来电");
            phaseDetail.setText("已配对设备正在响铃");
            setStatusDot(Ui.STATUS_BLUE);
            incomingActions.setVisibility(View.VISIBLE);
            activeActions.setVisibility(View.GONE);
            audioStatus.setText("接听后建立双向音频");
        } else if (active.dialing()) {
            phaseTitle.setText("正在呼叫");
            phaseDetail.setText("等待运营商接通");
            setStatusDot(Ui.STATUS_AMBER);
            incomingActions.setVisibility(View.GONE);
            activeActions.setVisibility(View.VISIBLE);
            callControls.setVisibility(View.GONE);
            hangupButton.setText("取消");
        } else if (active.active() || "held".equals(active.state)) {
            CallNotifier.clearIncoming(this, active.id);
            hangupButton.setText("挂断");
            phaseTitle.setText("AirSIM 通话");
            phaseDetail.setText("held".equals(active.state) ? "通话保持" : "通话中");
            setStatusDot(Ui.STATUS_GREEN);
            incomingActions.setVisibility(View.GONE);
            activeActions.setVisibility(View.VISIBLE);
            callControls.setVisibility(View.VISIBLE);
            if (activeSince == 0 && active.active()) activeSince = System.currentTimeMillis();
            if (active.active()) startAudioIfPossible();
            audioStatus.setText(CallAudioService.isRunning()
                    ? CallAudioService.status()
                    : (audioStarted ? "音频不可用" : "正在建立音频…"));
        } else if (active.terminal()) {
            setStatusDot(Ui.STATUS_RED);
            endAndFinish();
        }
    }

    private void answer() {
        if (ending) return;
        phaseDetail.setText("正在接听…");
        callId = callId == null ? "" : callId;
        RemoteState.ActiveCall active = RemoteState.active;
        if (active != null && active.relay) {
            sendRelayAction(active, "answer", "接听失败");
            return;
        }
        sendAction(api -> api.answer(callId), "接听失败");
    }

    private void sendRelayAction(RemoteState.ActiveCall active, String action, String label) {
        new Thread(() -> {
            String error = "";
            try {
                new RelayApi(host).callAction(relayCall(active), action);
            } catch (Exception failure) {
                error = failure.getMessage() == null ? label : failure.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                if (!finalError.isEmpty()) {
                    phaseDetail.setText(finalError);
                    toast(finalError);
                }
            });
        }, "airsim-relay-call-action").start();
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

    private void reject() {
        if (ending) return;
        ending = true;
        String target = callId;
        RemoteState.ActiveCall active = RemoteState.active;
        boolean relay = active != null && active.relay;
        new Thread(() -> {
            try {
                if (relay) new RelayApi(host).callAction(relayCall(active), "reject");
                else new AirSIMApi(host).reject(target);
            } catch (Exception ignored) {}
            runOnUiThread(() -> {
                CallNotifier.clearIncoming(this, target);
                finish();
            });
        }, "airsim-call-reject").start();
    }

    private void hangup() {
        if (ending) return;
        ending = true;
        String requested = callId;
        phaseDetail.setText("正在挂断…");
        RemoteState.ActiveCall active = RemoteState.active;
        boolean relay = active != null && active.relay;
        new Thread(() -> {
            String target = requested;
            if (relay) {
                try {
                    new RelayApi(host).callAction(relayCall(active), "end");
                } catch (Exception ignored) {}
            } else {
                AirSIMApi api;
                try {
                    api = new AirSIMApi(host);
                } catch (Exception invalid) {
                    runOnUiThread(this::finish);
                    return;
                }
                try {
                    if (target == null || target.isEmpty()) {
                        JSONObject status = api.status();
                        JSONObject raw = status.optJSONObject("active");
                        if (raw != null) target = raw.optString("id", "");
                    }
                    if (target != null && !target.isEmpty()) api.hangup(target);
                } catch (Exception ignored) {
                    // The call may already have ended; close the local surface anyway.
                }
            }
            String finalTarget = target == null ? "" : target;
            runOnUiThread(() -> {
                CallNotifier.clearIncoming(this, finalTarget);
                CallAudioService.stop(this);
                finish();
            });
        }, "airsim-call-hangup").start();
    }

    private void sendAction(Action action, String errorLabel) {
        String target = callId;
        new Thread(() -> {
            String error = "";
            try {
                action.run(new AirSIMApi(host));
            } catch (Exception failure) {
                error = failure.getMessage() == null ? errorLabel : failure.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                if (!finalError.isEmpty()) {
                    phaseDetail.setText(finalError);
                    toast(finalError);
                }
            });
        }, "airsim-call-control").start();
    }

    private interface Action {
        void run(AirSIMApi api) throws Exception;
    }

    private void startAudioIfPossible() {
        if (audioStarted || ending) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO);
            return;
        }
        audioStarted = true;
        RemoteState.ActiveCall active = RemoteState.active;
        if (active != null && active.relay) {
            CallAudioService.startRelay(this, host.agentId, callId, relayCall(active));
            audioStatus.setText("正在建立 Relay 音频…");
        } else {
            CallAudioService.start(this, host.agentId, callId);
            audioStatus.setText("正在建立双向音频…");
        }
    }

    /** Gateway toggle style: on = accent fill + white text, off = plain secondary button. */
    private void refreshToggle(TextView button, boolean on, String onText, String offText) {
        button.setText(on ? onText : offText);
        if (on) {
            button.setBackground(Ui.rounded(Ui.ACCENT, 14, 0, 0, this));
            button.setTextColor(Color.WHITE);
        } else {
            button.setBackground(Ui.rounded(Ui.SURFACE_HIGH, 14, Ui.BORDER, 1, this));
            button.setTextColor(Ui.TEXT);
        }
    }

    /** Gateway status dot: color follows the call state. */
    private void setStatusDot(int color) {
        if (statusDot != null) statusDot.setBackground(Ui.rounded(color, 5, 0, 0, this));
    }

    private void toggleMute() {
        boolean muted = !CallAudioService.isMuted();
        CallAudioService.setMuted(muted);
        refreshToggle(muteButton, muted, "取消静音", "静音");
        RemoteState.ActiveCall active = RemoteState.active;
        if (active != null && active.relay) return;
        final RemoteHost target = host;
        new Thread(() -> {
            try {
                new AirSIMApi(target).setMuted(muted);
            } catch (Exception ignored) {}
        }, "airsim-mute").start();
    }

    private void toggleSpeaker() {
        boolean speaker = !CallAudioService.isSpeaker();
        CallAudioService.setSpeaker(speaker);
        refreshToggle(speakerButton, speaker, "听筒", "扬声器");
    }

    private void sendDtmf(String digit) {
        String target = callId;
        RemoteState.ActiveCall active = RemoteState.active;
        boolean relay = active != null && active.relay;
        new Thread(() -> {
            try {
                if (relay) new RelayApi(host).dtmf(
                        active.agentId == null || active.agentId.isEmpty()
                                ? host.agentId : active.agentId,
                        relayCall(active), digit);
                else new AirSIMApi(host).dtmf(target, digit);
            } catch (Exception error) {
                runOnUiThread(() -> toast("DTMF 发送失败"));
            }
        }, "airsim-dtmf").start();
    }

    private void updateTimer() {
        if (activeSince <= 0 || timerView == null) return;
        long seconds = (System.currentTimeMillis() - activeSince) / 1000;
        timerView.setText(String.format(java.util.Locale.ROOT, "%02d:%02d",
                seconds / 60, seconds % 60));
        if (CallAudioService.isRunning()) audioStatus.setText(CallAudioService.status());
    }

    private void endAndFinish() {
        if (ending) return;
        ending = true;
        running = false;
        CallAudioService.stop(this);
        handler.postDelayed(() -> {
            if (!isFinishing()) finish();
        }, 400);
    }

    private RemoteHost findHost(String hostId) {
        HostStore store = new HostStore(this);
        RemoteHost active = store.active();
        if (active == null || hostId == null || hostId.isEmpty()
                || hostId.equals(active.agentId)) return active;
        for (RemoteHost item : store.hosts()) if (hostId.equals(item.agentId)) return item;
        return null;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String incomingCall = intent.getStringExtra(EXTRA_CALL_ID);
        if (incomingCall != null && !incomingCall.isEmpty()) callId = incomingCall;
        String action = intent.getStringExtra(EXTRA_ACTION);
        if (ACTION_ANSWER.equals(action)) answer();
        else if (ACTION_REJECT.equals(action)) reject();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                                     int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_AUDIO && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startAudioIfPossible();
        } else if (requestCode == REQUEST_AUDIO) {
            phaseDetail.setText("未授权麦克风，仍可控制通话但无法双向语音");
        }
    }

    @Override protected void onDestroy() {
        running = false;
        handler.removeCallbacks(timerTask);
        if (pollThread != null) pollThread.interrupt();
        super.onDestroy();
    }
}
