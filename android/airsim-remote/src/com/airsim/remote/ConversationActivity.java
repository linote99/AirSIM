package com.airsim.remote;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** SMS thread backed by the paired Android host. */
public final class ConversationActivity extends Activity {
    public static final String EXTRA_PEER = "peer";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            render();
            handler.postDelayed(this, 1_500);
        }
    };
    private String peer;
    private MessageStore messages;
    private HostStore hosts;
    private LinearLayout messageList;
    private ScrollView scroll;
    private EditText input;
    private TextView send;
    private String lastSignature = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
        peer = getIntent().getStringExtra(EXTRA_PEER);
        if (peer == null || peer.isBlank()) {
            finish();
            return;
        }
        messages = new MessageStore(this);
        hosts = new HostStore(this);
        messages.markRead(peer);
        setContentView(buildPage());
        Ui.applySystemBarTheme(this);
    }

    private View buildPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applySystemBars(this, root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 18), Ui.dp(this, 8));
        TextView back = Ui.circleBackButton(this);
        back.setOnClickListener(ignored -> finish());
        header.addView(back);
        TextView title = Ui.label(this, peer, 20, Ui.TEXT, Gravity.START);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = Ui.dp(this, 12);
        header.addView(title, titleParams);
        root.addView(header);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        messageList = new LinearLayout(this);
        messageList.setOrientation(LinearLayout.VERTICAL);
        messageList.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 18));
        scroll.addView(messageList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 12));
        composer.setBackgroundColor(Ui.BG);
        input = Ui.input(this, "短信内容", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setMaxLines(5);
        composer.addView(input, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        send = Ui.primaryButton(this, "发送", Ui.ACCENT);
        send.setOnClickListener(ignored -> sendMessage());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.leftMargin = Ui.dp(this, 8);
        composer.addView(send, sendParams);
        root.addView(composer);
        return root;
    }

    private void render() {
        render(false);
    }

    private void render(boolean force) {
        if (messageList == null) return;
        List<JSONObject> values = messages.messages(peer);
        String signature = values.toString();
        if (!force && signature.equals(lastSignature) && messageList.getChildCount() > 0) {
            return;
        }
        lastSignature = signature;
        messageList.removeAllViews();
        if (values.isEmpty()) {
            LinearLayout empty = Ui.card(this);
            empty.addView(Ui.label(this, "暂无消息", 17, Ui.TEXT, Gravity.START));
            empty.addView(Ui.description(this, "发送一条短信开始会话。"), Ui.top(this, 4));
            messageList.addView(empty);
        } else {
            for (JSONObject value : values) messageList.addView(bubble(value), Ui.top(this, 7));
        }
        if (input == null || !input.hasFocus()) {
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private View bubble(JSONObject value) {
        boolean outgoing = value.optBoolean("outgoing", false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(outgoing ? Gravity.END : Gravity.START);
        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(Ui.dp(this, 13), Ui.dp(this, 10), Ui.dp(this, 13), Ui.dp(this, 9));
        bubble.setBackground(Ui.rounded(outgoing ? Ui.ACCENT : Ui.SURFACE_HIGH,
                16, outgoing ? 0 : Ui.BORDER, outgoing ? 0 : 1, this));
        TextView body = Ui.label(this, value.optString("body", ""), 15,
                outgoing ? Ui.BG : Ui.TEXT, Gravity.START);
        body.setTextIsSelectable(true);
        body.setMaxWidth(Ui.dp(this, 280));
        bubble.addView(body);
        TextView time = Ui.label(this, formatTime(value.optString("timestamp", "")), 10,
                outgoing ? 0XAA07101A : Ui.MUTED, Gravity.END);
        bubble.addView(time, Ui.top(this, 3));
        row.addView(bubble);
        return row;
    }

    private void sendMessage() {
        String body = input.getText().toString().trim();
        if (body.isEmpty()) return;
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            return;
        }
        send.setEnabled(false);
        send.setText("发送中…");
        boolean relay = "relay".equals(RemoteState.transport)
                || (host.hasRelay() && host.relayPreferred());
        new Thread(() -> {
            String error = "";
            try {
                if (relay) {
                    new RelayApi(host).sendSms(host.agentId, peer, body);
                    DebugLog.log(this, "sms", "sent relay to=" + DebugLog.mask(peer));
                } else {
                    new AirSIMApi(host).sendSms(peer, body);
                    DebugLog.log(this, "sms", "sent lan to=" + DebugLog.mask(peer));
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "短信发送失败" : failure.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                send.setEnabled(true);
                send.setText("发送");
                if (!finalError.isEmpty()) {
                    toast(finalError);
                    return;
                }
                messages.addOutgoing(peer, body);
                input.setText("");
                render(true);
            });
        }, "airsim-sms-send").start();
    }

    private static String formatTime(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        try {
            return DateTimeFormatter.ofPattern("HH:mm")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.parse(iso));
        } catch (Exception ignored) {
            return "";
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onResume() {
        super.onResume();
        messages.markRead(peer);
        handler.removeCallbacks(refreshTask);
        handler.post(refreshTask);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refreshTask);
        super.onPause();
    }
}
