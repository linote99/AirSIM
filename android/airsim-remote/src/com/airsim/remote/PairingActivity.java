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
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.Map;

/** Discovery + six-digit encrypted pairing with an AirSIM Android host. */
public final class PairingActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, PairingClient.Discovery> discovered = new LinkedHashMap<>();
    private PairingBrowser browser;
    private EditText hostInput;
    private EditText portInput;
    private EditText codeInput;
    private TextView status;
    private TextView pairButton;
    private LinearLayout discoveredContainer;
    private PairingClient.Discovery selected;
    private volatile boolean pairing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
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
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 10));
        TextView back = Ui.circleBackButton(this);
        back.setOnClickListener(ignored -> finish());
        header.addView(back);
        TextView heading = Ui.title(this, "配对新设备");
        LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        headingParams.leftMargin = Ui.dp(this, 14);
        header.addView(heading, headingParams);
        root.addView(header);

        LinearLayout content = Ui.pageRoot(this);
        LinearLayout intro = Ui.card(this);
        intro.addView(Ui.overline(this, "一次性加密配对"));
        intro.addView(Ui.label(this, "在设备上打开配对窗口", 18, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        intro.addView(Ui.description(this, "安卓 AirSIM「配对 iPhone」会显示六位码和地址。"
                + "本机只保存派生出的 VoWLAN 密钥，不会读取安卓短信或联系人。"), Ui.top(this, 6));
        content.addView(intro);

        content.addView(Ui.sectionTitle(this, "自动发现"), Ui.top(this, 20));
        status = Ui.description(this, "正在扫描同一 Wi-Fi 下的配对窗口…");
        content.addView(status, Ui.top(this, 6));
        discoveredContainer = new LinearLayout(this);
        discoveredContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(discoveredContainer, Ui.top(this, 6));

        content.addView(Ui.sectionTitle(this, "手动地址"), Ui.top(this, 20));
        LinearLayout manual = Ui.card(this);
        hostInput = Ui.input(this, "安卓局域网 IPv4 / Tailscale 地址",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        manual.addView(hostInput);
        portInput = Ui.input(this, "配对端口（安卓配对页显示）", InputType.TYPE_CLASS_NUMBER);
        manual.addView(portInput, Ui.top(this, 8));
        codeInput = Ui.input(this, "六位配对码", InputType.TYPE_CLASS_NUMBER);
        codeInput.setSingleLine(true);
        manual.addView(codeInput, Ui.top(this, 8));
        pairButton = Ui.primaryButton(this, "加密配对", Ui.ACCENT);
        pairButton.setOnClickListener(ignored -> pair());
        manual.addView(pairButton, Ui.top(this, 12));
        content.addView(manual, Ui.top(this, 8));

        content.addView(Ui.description(this, "配对窗口仅两分钟有效。首次使用请让两台设备在同一 Wi-Fi；"
                + "Tailscale 地址可直接填写 100.x.y.z，但安卓端必须已允许自定义私网。"),
                Ui.top(this, 12));
        root.addView(Ui.scroll(this, content), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private void pair() {
        if (pairing) return;
        String code = codeInput.getText().toString().trim();
        if (!code.matches("[0-9]{6}")) {
            toast("请输入六位配对码");
            return;
        }
        String host = hostInput.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException invalid) {
            toast("请输入安卓配对页显示的端口");
            return;
        }
        if (host.isEmpty() || port <= 0 || port > 65535) {
            toast("请输入有效的安卓地址和端口");
            return;
        }
        String secret = PairingCrypto.base64URL(PairingCrypto.randomSecret());
        PairingClient.Discovery target = selected;
        if (target == null || !host.equals(target.host) || port != target.port) target = null;
        PairingClient.Discovery finalTarget = target;
        pairing = true;
        setBusy(true, "正在与设备完成加密配对…");
        new Thread(() -> {
            String error = "";
            RemoteHost paired = null;
            try {
                paired = finalTarget == null
                        ? PairingClient.pairManual(host, port, code, secret)
                        : PairingClient.pairDiscovered(finalTarget, code, secret);
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "配对失败" : failure.getMessage();
            }
            String finalError = error;
            RemoteHost finalPaired = paired;
            runOnUiThread(() -> {
                pairing = false;
                setBusy(false, finalError.isEmpty() ? "配对成功" : finalError);
                if (finalPaired != null) {
                    HostStore store = new HostStore(this);
                    store.save(finalPaired);
                    store.setActive(finalPaired.agentId);
                    RemoteConnectionService.start(this);
                    Toast.makeText(this, "已连接 " + finalPaired.displayName(),
                            Toast.LENGTH_SHORT).show();
                    handler.postDelayed(this::finish, 450);
                }
            });
        }, "airsim-pairing").start();
    }

    private void setBusy(boolean busy, String text) {
        pairButton.setEnabled(!busy);
        pairButton.setText(busy ? "正在配对…" : "加密配对");
        status.setText(text);
        status.setTextColor(busy ? Ui.WARNING : Ui.MUTED);
    }

    private void showDiscovered(PairingClient.Discovery discovery) {
        String key = discovery.host + ":" + discovery.port;
        if (discovered.containsKey(key)) return;
        discovered.put(key, discovery);
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        card.addView(Ui.label(this, discovery.host, 15, Ui.TEXT, Gravity.START));
        card.addView(Ui.description(this, "配对端口 " + discovery.port + " · "
                + (discovery.expiresAtMillis > 0
                ? "窗口剩余约 " + Math.max(0, (discovery.expiresAtMillis
                - System.currentTimeMillis()) / 1000) + " 秒" : "窗口已广播")),
                Ui.top(this, 3));
        TextView choose = Ui.secondaryButton(this, "选择此设备");
        choose.setOnClickListener(ignored -> {
            selected = discovery;
            hostInput.setText(discovery.host);
            portInput.setText(String.valueOf(discovery.port));
            codeInput.requestFocus();
            status.setText("已选择 " + discovery.host + "，请输入安卓端显示的六位码");
            status.setTextColor(Ui.ACCENT);
        });
        card.addView(choose, Ui.top(this, 9));
        discoveredContainer.addView(card, Ui.top(this, 8));
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (browser == null) {
            browser = new PairingBrowser(this, new PairingBrowser.Listener() {
                @Override public void onService(PairingClient.Discovery discovery) {
                    showDiscovered(discovery);
                }

                @Override public void onState(String state) {
                    if (!pairing) {
                        status.setText(state);
                        status.setTextColor(Ui.MUTED);
                    }
                }

                @Override public void onError(String message) {
                    if (!pairing) {
                        status.setText(message);
                        status.setTextColor(Ui.WARNING);
                    }
                }
            });
        }
        browser.start();
    }

    @Override protected void onPause() {
        if (browser != null) browser.close();
        browser = null;
        super.onPause();
    }
}
