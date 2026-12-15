package com.airsim.remote;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** New SMS compose page (opened from the SMS tab's floating "+").
 *  Recipient + content + Send, styled like the system messaging app.
 *  v31: a SIM picker row (SIM 1 / SIM 2) shows above Send when the
 *  paired device reports more than one SIM slot in /v1/health; the
 *  choice is sent as sim_account. Single-SIM devices keep the old
 *  behaviour (no sim_account). After a successful send, the
 *  conversation with that peer opens so the sent message is visible. */
public final class NewMessageActivity extends Activity {
    private MessageStore messages;
    private HostStore hosts;
    private EditText recipient;
    private EditText content;
    private TextView counter;
    private TextView send;
    private boolean sending;
    private LinearLayout simPickerRow;
    private java.util.List<TextView> simPickerButtons;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
        messages = new MessageStore(this);
        hosts = new HostStore(this);
        setContentView(buildPage());
        Ui.applySystemBarTheme(this);
    }

    private ViewGroup buildPage() {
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
        TextView title = Ui.label(this, "新短信", 20, Ui.TEXT, Gravity.START);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = Ui.dp(this, 12);
        header.addView(title, titleParams);
        root.addView(header);

        LinearLayout body = Ui.pageRoot(this);
        LinearLayout recipientCard = Ui.card(this);
        recipient = Ui.input(this, "收件人号码", InputType.TYPE_CLASS_PHONE);
        recipient.addTextChangedListener(refreshWatcher());
        recipientCard.addView(recipient);
        body.addView(recipientCard);

        LinearLayout contentCard = Ui.card(this);
        content = Ui.input(this, "短信内容", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        content.setSingleLine(false);
        content.setMaxLines(5);
        content.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                counter.setText(s.length() + " 字符");
                refreshSendState();
            }
        });
        contentCard.addView(content);
        counter = Ui.label(this, "0 字符", 12, Ui.MUTED, Gravity.END);
        contentCard.addView(counter, Ui.top(this, 6));
        body.addView(contentCard, Ui.top(this, 12));

        simPickerRow = Ui.row(this);
        simPickerButtons = new java.util.ArrayList<>();
        body.addView(simPickerRow, Ui.top(this, 12));
        refreshSimPicker();

        send = Ui.primaryButton(this, "发送", Ui.ACCENT);
        send.setOnClickListener(ignored -> sendMessage());
        body.addView(send, Ui.top(this, 16));
        refreshSendState();

        ScrollView scroll = Ui.scroll(this, body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextWatcher refreshWatcher() {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                refreshSendState();
            }
        };
    }

    /** Send button is grey until both fields are filled (sending owns it while running). */
    private void refreshSendState() {
        if (send == null || sending) return;
        boolean ready = recipient != null && content != null
                && !recipient.getText().toString().trim().isEmpty()
                && !content.getText().toString().trim().isEmpty();
        send.setBackground(Ui.rounded(ready ? Ui.ACCENT : Ui.SURFACE_HIGH, 14, 0, 0, this));
        send.setTextColor(ready ? Color.WHITE : Ui.MUTED);
    }

    /** v31: 新短信页的 SIM 选择器，与拨号页共用 SimSlots 的选择；
     *  只有设备上报多卡时显示，单卡时隐藏。 */
    private void refreshSimPicker() {
        if (simPickerRow == null) return;
        simPickerRow.removeAllViews();
        if (simPickerButtons == null) simPickerButtons = new java.util.ArrayList<>();
        simPickerButtons.clear();
        java.util.List<SimSlots.Slot> slots = SimSlots.available();
        if (slots.size() <= 1) {
            simPickerRow.setVisibility(android.view.View.GONE);
            return;
        }
        simPickerRow.setVisibility(android.view.View.VISIBLE);
        RemoteHost host = hosts.active();
        String agentId = host == null ? null : host.agentId;
        String selected = SimSlots.selectedSim(this, agentId);
        for (int i = 0; i < slots.size(); i++) {
            SimSlots.Slot slot = slots.get(i);
            TextView btn = Ui.secondaryButton(this, slot.label);
            btn.setTextColor(slot.id.equals(selected) ? Ui.ACCENT : Ui.TEXT);
            btn.setOnClickListener(ignored -> {
                SimSlots.setSelectedSim(this, agentId, slot.id);
                refreshSimPicker();
            });
            simPickerRow.addView(btn, i == 0 ? Ui.weightEnd(this) : Ui.weightStart(this));
            simPickerButtons.add(btn);
        }
    }

    private void sendMessage() {
        if (sending) return;
        String peer = recipient.getText().toString().trim();
        if (peer.isEmpty()) {
            toast("请先输入收件人号码");
            return;
        }
        String body = content.getText().toString().trim();
        if (body.isEmpty()) {
            toast("请先输入短信内容");
            return;
        }
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            return;
        }
        sending = true;
        send.setText("发送中…");
        send.setBackground(Ui.rounded(Ui.SURFACE_HIGH, 14, 0, 0, this));
        send.setTextColor(Ui.MUTED);
        boolean relay = "relay".equals(RemoteState.transport)
                || (host.hasRelay() && host.relayPreferred());
        String simAccount = SimSlots.selectedSim(this, host.agentId);
        new Thread(() -> {
            String error = "";
            try {
                if (relay) {
                    new RelayApi(host).sendSms(host.agentId, peer, body, simAccount);
                    DebugLog.log(this, "sms", "sent relay to=" + DebugLog.mask(peer));
                } else {
                    new AirSIMApi(host).sendSms(peer, body, simAccount);
                    DebugLog.log(this, "sms", "sent lan to=" + DebugLog.mask(peer));
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "短信发送失败" : failure.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                sending = false;
                send.setText("发送");
                refreshSendState();
                if (!finalError.isEmpty()) {
                    toast(finalError);
                    return;
                }
                messages.addOutgoing(peer, body);
                startActivity(new Intent(this, ConversationActivity.class)
                        .putExtra(ConversationActivity.EXTRA_PEER, peer));
                finish();
            });
        }, "airsim-sms-new").start();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
