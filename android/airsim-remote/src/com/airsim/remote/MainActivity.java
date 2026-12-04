package com.airsim.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/** iOS-style remote client: calls, messages, paired hosts and settings. */
public final class MainActivity extends Activity {
    private enum Page { CALLS, MESSAGES, DEVICES, SETTINGS }

    private static final int REQUEST_PERMISSIONS = 200;
    private static final int REQUEST_AUDIO = 201;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = new Runnable() {
        @Override public void run() {
            refreshHeader();
            refreshPage();
            handler.postDelayed(this, 1_500);
        }
    };

    private HostStore hosts;
    private MessageStore messages;
    private CallHistoryStore callHistory;
    private FrameLayout content;
    private LinearLayout bottomBar;
    private TextView subtitle;
    private View statusDot;
    private Page page = Page.CALLS;
    private final java.util.Map<Page, TextView> navItems = new java.util.LinkedHashMap<>();

    private TextView callsStatus;
    private TextView callsDetail;
    private LinearLayout activeCard;
    private TextView activeTitle;
    private TextView activeDetail;
    private TextView activeAction;
    private LinearLayout recentContainer;
    private EditText dialNumber;
    private TextView dialButton;
    private LinearLayout threadsContainer;
    private LinearLayout devicesContainer;
    private LinearLayout settingsPermissions;
    private String lastMessagesSignature;
    private int lastRecentSignature = Integer.MIN_VALUE;
    private String openedIncomingCall = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
        hosts = new HostStore(this);
        messages = new MessageStore(this);
        callHistory = new CallHistoryStore(this);
        configureWindow();
        setContentView(buildShell());
        Ui.applySystemBarTheme(this);
        showPage(Page.CALLS);
        requestInitialPermissions();
        if (hosts.active() != null) RemoteConnectionService.start(this);
        if (getIntent() != null && "messages".equals(getIntent().getStringExtra("page"))) {
            showPage(Page.MESSAGES);
        }
    }

    private void configureWindow() {
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        Ui.applySystemBars(this, root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 10));
        header.addView(Ui.overline(this, "AIRSIM REMOTE"));
        TextView title = Ui.label(this, "AirSIM", 30, Ui.TEXT, Gravity.START);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, Ui.top(this, 2));
        LinearLayout statusRow = Ui.row(this);
        statusDot = Ui.dot(this, Ui.MUTED);
        statusRow.addView(statusDot);
        subtitle = Ui.label(this, "尚未配对", 13, Ui.MUTED, Gravity.START);
        statusRow.addView(subtitle);
        header.addView(statusRow, Ui.top(this, 5));
        root.addView(header);

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 8));
        bottomBar.setBackgroundColor(Ui.SURFACE);
        addNav(Page.CALLS, "通话", "ic_nav_phone");
        addNav(Page.MESSAGES, "短信", "ic_nav_message");
        addNav(Page.DEVICES, "设备", "ic_nav_bluetooth");
        addNav(Page.SETTINGS, "设置", "ic_nav_settings");
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 72)));
        return root;
    }

    private void addNav(Page target, String label, String iconName) {
        TextView item = Ui.label(this, label, 11, Ui.MUTED, Gravity.CENTER);
        int iconId = getResources().getIdentifier(iconName, "drawable", getPackageName());
        android.graphics.drawable.Drawable drawable = iconId != 0 ? getDrawable(iconId) : null;
        if (drawable != null) {
            int size = Ui.dp(this, 24);
            drawable.setBounds(0, 0, size, size);
            item.setCompoundDrawables(null, drawable, null, null);
        }
        item.setCompoundDrawableTintList(ColorStateList.valueOf(Ui.MUTED));
        item.setCompoundDrawablePadding(Ui.dp(this, 4));
        item.setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 3));
        item.setOnClickListener(ignored -> showPage(target));
        navItems.put(target, item);
        bottomBar.addView(item, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private void showPage(Page target) {
        page = target;
        for (java.util.Map.Entry<Page, TextView> item : navItems.entrySet()) {
            boolean selected = item.getKey() == target;
            item.getValue().setTextColor(selected ? Ui.ACCENT : Ui.MUTED);
            item.getValue().setCompoundDrawableTintList(
                    ColorStateList.valueOf(selected ? Ui.ACCENT : Ui.MUTED));
        }
        content.removeAllViews();
        callsStatus = null;
        callsDetail = null;
        activeCard = null;
        activeTitle = null;
        activeDetail = null;
        activeAction = null;
        recentContainer = null;
        dialNumber = null;
        dialButton = null;
        threadsContainer = null;
        devicesContainer = null;
        settingsPermissions = null;
        View view = switch (target) {
            case CALLS -> callsPage();
            case MESSAGES -> messagesPage();
            case DEVICES -> devicesPage();
            case SETTINGS -> settingsPage();
        };
        content.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (target == Page.CALLS) {
            lastRecentSignature = Integer.MIN_VALUE;
        } else if (target == Page.MESSAGES) {
            lastMessagesSignature = null;
            refreshMessages();
        } else if (target == Page.DEVICES) {
            refreshDevices();
        } else if (target == Page.SETTINGS) {
            refreshSettings();
        }
        refreshHeader();
        refreshPage();
    }

    private View callsPage() {
        LinearLayout root = Ui.pageRoot(this);
        root.addView(Ui.title(this, "通话"));

        LinearLayout connection = Ui.card(this);
        connection.addView(Ui.overline(this, "连接"));
        callsStatus = Ui.label(this, "检查中", 18, Ui.TEXT, Gravity.START);
        callsStatus.setTypeface(Typeface.DEFAULT_BOLD);
        connection.addView(callsStatus, Ui.top(this, 5));
        callsDetail = Ui.label(this, "", 12, Ui.MUTED, Gravity.START);
        connection.addView(callsDetail, Ui.top(this, 4));
        LinearLayout actions = Ui.row(this);
        TextView pair = Ui.secondaryButton(this, "配对设备");
        pair.setOnClickListener(ignored -> startActivity(new Intent(this, PairingActivity.class)));
        actions.addView(pair, Ui.weightEnd(this));
        TextView reconnect = Ui.secondaryButton(this, "重新连接");
        reconnect.setOnClickListener(ignored -> restartConnection());
        actions.addView(reconnect, Ui.weightStart(this));
        connection.addView(actions, Ui.top(this, 10));
        root.addView(connection, Ui.top(this, 14));

        activeCard = Ui.card(this);
        activeCard.setBackground(Ui.rounded(Ui.SURFACE_HIGH, 20, Ui.BORDER, 1, this));
        activeCard.setVisibility(View.GONE);
        activeTitle = Ui.label(this, "", 22, Ui.TEXT, Gravity.START);
        activeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        activeCard.addView(activeTitle);
        activeDetail = Ui.label(this, "", 13, Ui.MUTED, Gravity.START);
        activeCard.addView(activeDetail, Ui.top(this, 5));
        activeAction = Ui.primaryButton(this, "返回通话", Ui.ACCENT);
        activeAction.setOnClickListener(ignored -> openActiveCall());
        activeCard.addView(activeAction, Ui.top(this, 10));
        root.addView(activeCard, Ui.top(this, 10));

        LinearLayout dial = Ui.card(this);
        dial.addView(Ui.overline(this, "拨号"));
        dialNumber = Ui.input(this, "输入电话号码", android.text.InputType.TYPE_CLASS_PHONE);
        dial.addView(dialNumber, Ui.top(this, 8));
        dialButton = Ui.primaryButton(this, "通过已配对设备拨号", Ui.BLUE);
        dialButton.setOnClickListener(ignored -> startDial());
        dial.addView(dialButton, Ui.top(this, 12));
        dial.addView(Ui.description(this, "通话由已配对设备的运营商 SIM 完成；"
                + "音频走同一 Wi-Fi 的 VoWLAN。"), Ui.top(this, 8));
        root.addView(dial, Ui.top(this, 10));

        root.addView(Ui.sectionTitle(this, "最近通话"), Ui.top(this, 22));
        recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(recentContainer, Ui.top(this, 8));
        return Ui.scroll(this, root);
    }

    private View messagesPage() {
        LinearLayout root = Ui.pageRoot(this);
        LinearLayout heading = Ui.row(this);
        heading.addView(Ui.title(this, "短信"), Ui.weight());
        TextView refresh = Ui.secondaryButton(this, "刷新");
        refresh.setOnClickListener(ignored -> {
            RemoteConnectionService.start(this);
            toast("正在从已配对设备同步");
        });
        heading.addView(refresh);
        root.addView(heading, Ui.top(this, 0));
        root.addView(Ui.description(this, "短信发送和接收均通过已配对设备。"),
                Ui.top(this, 6));
        threadsContainer = new LinearLayout(this);
        threadsContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(threadsContainer, Ui.top(this, 14));
        return Ui.scroll(this, root);
    }

    private View devicesPage() {
        LinearLayout root = Ui.pageRoot(this);
        root.addView(Ui.title(this, "设备"));
        root.addView(Ui.description(this, "一个 AirSIM 远程客户端可保存多台已配对设备；"
                + "拨号和短信使用当前选中的设备。"), Ui.top(this, 6));
        TextView pair = Ui.primaryButton(this, "配对新设备", Ui.ACCENT);
        pair.setOnClickListener(ignored -> startActivity(new Intent(this, PairingActivity.class)));
        root.addView(pair, Ui.top(this, 14));
        devicesContainer = new LinearLayout(this);
        devicesContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(devicesContainer, Ui.top(this, 14));
        TextView disconnect = Ui.dangerButton(this, "删除当前配对");
        disconnect.setOnClickListener(ignored -> confirmForget());
        root.addView(disconnect, Ui.top(this, 18));
        return Ui.scroll(this, root);
    }

    private View settingsPage() {
        LinearLayout root = Ui.pageRoot(this);
        root.addView(Ui.title(this, "设置"));
        root.addView(Ui.overline(this, "连接与权限"), Ui.top(this, 14));
        settingsPermissions = new LinearLayout(this);
        settingsPermissions.setOrientation(LinearLayout.VERTICAL);
        root.addView(settingsPermissions, Ui.top(this, 8));

        LinearLayout about = Ui.card(this);
        about.addView(Ui.overline(this, "关于"));
        about.addView(Ui.label(this, "AirSIM 远程客户端", 17, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        about.addView(Ui.description(this, "版本 " + versionName()
                + " · 通过 VoWLAN 控制已配对设备\n"
                + "不承载 SIM、不读取本机短信、不替代紧急呼叫。"), Ui.top(this, 5));
        root.addView(about, Ui.top(this, 18));

        // UI优化卡片（和“关于”一样有框）：简单注明优化内容，底部保留两个链接
        LinearLayout uiCard = Ui.card(this);
        uiCard.addView(Ui.overline(this, "UI优化"));
        uiCard.addView(Ui.label(this, "MIUI 风格界面", 17, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        uiCard.addView(Ui.description(this, "自适应深浅色主题、圆形拨号盘、通话状态圆点、"
                + "Lino 风格黑底图标。"), Ui.top(this, 5));
        LinearLayout links = Ui.row(this);
        links.setGravity(Gravity.CENTER);
        View github = friendLink("ic_github", "GitHub · linote99", "https://github.com/linote99", true);
        ((LinearLayout) github).setGravity(Gravity.CENTER);
        links.addView(github, Ui.weight());
        View lino = friendLink("ic_lino", "Lino笔记", "https://www.linote.top", false);
        ((LinearLayout) lino).setGravity(Gravity.CENTER);
        links.addView(lino, Ui.weight());
        uiCard.addView(links, Ui.top(this, 12));
        root.addView(uiCard, Ui.top(this, 18));
        return Ui.scroll(this, root);
    }

    /** 小字友情链接行：图标 + 文字，点击用浏览器打开。tint=false 时图标保持原色（品牌图标）。 */
    private View friendLink(String iconName, String label, String url, boolean tint) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int iconId = getResources().getIdentifier(iconName, "drawable", getPackageName());
        if (iconId != 0) {
            android.graphics.drawable.Drawable d = getDrawable(iconId);
            if (d != null) {
                if (tint) d.setColorFilter(Ui.MUTED, android.graphics.PorterDuff.Mode.SRC_IN);
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageDrawable(d);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        Ui.dp(this, 18), Ui.dp(this, 18));
                p.rightMargin = Ui.dp(this, 8);
                row.addView(iv, p);
            }
        }
        row.addView(Ui.label(this, label, 14, Ui.MUTED, Gravity.START));
        row.setOnClickListener(ignored -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (RuntimeException e) {
                toast("无法打开链接");
            }
        });
        return row;
    }

    private void refreshHeader() {
        if (subtitle == null) return;
        RemoteHost host = hosts.active();
        RemoteState.ActiveCall active = RemoteState.active;
        if (host == null) {
            statusDot.setBackground(Ui.rounded(Ui.MUTED, 7, 0, 0, this));
            subtitle.setText("尚未配对设备");
            return;
        }
        int color = switch (RemoteState.connection) {
            case ONLINE -> Ui.SUCCESS;
            case CONNECTING -> Ui.WARNING;
            default -> Ui.DANGER;
        };
        statusDot.setBackground(Ui.rounded(color, 7, 0, 0, this));
        String text;
        if (active != null && active.ringing()) text = "来电 · " + active.title();
        else if (active != null) text = "通话中 · " + active.title();
        else if (RemoteState.connection == RemoteState.Connection.ONLINE) {
            text = host.displayName() + ("relay".equals(RemoteState.transport)
                    ? " · Relay 在线" : " · 在线");
        } else if (RemoteState.connection == RemoteState.Connection.CONNECTING) {
            text = "正在连接 " + host.displayName();
        } else {
            text = host.displayName() + " · 离线";
        }
        subtitle.setText(text);
        if (active != null && active.ringing() && !active.id.equals(openedIncomingCall)) {
            openedIncomingCall = active.id;
            startActivity(new Intent(this, CallActivity.class)
                    .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                    .putExtra(CallActivity.EXTRA_CALL_ID, active.id));
        } else if (active == null || !active.ringing()) {
            openedIncomingCall = "";
        }
    }

    private void refreshPage() {
        switch (page) {
            case CALLS -> refreshCalls();
            case MESSAGES -> {
                if (threadsContainer == null) return;
                String signature = messageSignature();
                if (!signature.equals(lastMessagesSignature)) refreshMessages();
            }
            case DEVICES, SETTINGS -> {
                // These pages only change after a user action or a permission
                // return; rebuilding them on every timer would disrupt taps.
            }
        }
    }

    private void refreshCalls() {
        if (callsStatus == null) return;
        RemoteHost host = hosts.active();
        if (host == null) {
            callsStatus.setText("尚未配对");
            callsStatus.setTextColor(Ui.WARNING);
            callsDetail.setText("先配对一个设备，才能远程拨号、接听和收发短信。");
        } else {
            boolean online = RemoteState.connection == RemoteState.Connection.ONLINE;
            callsStatus.setText(online
                    ? ("relay".equals(RemoteState.transport) ? "Relay 已连接" : "已连接")
                    : "离线");
            callsStatus.setTextColor(online ? Ui.SUCCESS : Ui.DANGER);
            callsDetail.setText(host.displayName() + "  "
                    + ("relay".equals(RemoteState.transport)
                    ? (host.relayUrl == null ? "Relay" : host.relayUrl)
                    : host.addressLine())
                    + (RemoteState.lastError.isEmpty() ? "" : "\n" + RemoteState.lastError));
        }
        RemoteState.ActiveCall active = RemoteState.active;
        if (active == null) {
            activeCard.setVisibility(View.GONE);
        } else {
            activeCard.setVisibility(View.VISIBLE);
            activeTitle.setText(active.ringing() ? "来电 · " + active.title()
                    : active.title());
            activeDetail.setText(activeStateText(active));
            activeAction.setText(active.ringing() ? "查看来电" : "返回通话");
        }
        if (recentContainer != null) {
            List<JSONObject> records = callHistory.recent();
            int signature = records.toString().hashCode();
            if (signature != lastRecentSignature) {
                lastRecentSignature = signature;
                recentContainer.removeAllViews();
                if (records.isEmpty()) {
                    recentContainer.addView(Ui.description(this, "暂无通话记录"));
                } else {
                    for (JSONObject record : records) recentContainer.addView(callRow(record),
                            Ui.top(this, 6));
                }
            }
        }
    }

    private String messageSignature() {
        StringBuilder signature = new StringBuilder();
        for (MessageStore.ThreadSummary thread : messages.threads()) {
            signature.append(thread.peer).append('\u0000')
                    .append(thread.timestamp).append('\u0000')
                    .append(thread.unread).append('\u0000')
                    .append(thread.lastText).append('\n');
        }
        return signature.toString();
    }

    private View callRow(JSONObject record) {
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout top = Ui.row(this);
        boolean incoming = "incoming".equals(record.optString("direction"));
        boolean missed = record.optBoolean("missed", false);
        TextView number = Ui.label(this, record.optString("number", "未知号码"), 16,
                missed ? Ui.DANGER : Ui.TEXT, Gravity.START);
        number.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(number, Ui.weight());
        TextView state = Ui.label(this, missed ? "未接" : incoming ? "呼入" : "呼出",
                12, missed ? Ui.DANGER : Ui.MUTED, Gravity.END);
        top.addView(state);
        card.addView(top);
        card.addView(Ui.description(this, formatTime(record.optString("ended_at",
                record.optString("updated_at", record.optString("started_at", ""))))),
                Ui.top(this, 3));
        card.setOnClickListener(ignored -> {
            if (dialNumber != null) dialNumber.setText(record.optString("number", ""));
        });
        return card;
    }

    private void refreshMessages() {
        if (threadsContainer == null) return;
        threadsContainer.removeAllViews();
        List<MessageStore.ThreadSummary> threads = messages.threads();
        lastMessagesSignature = messageSignature();
        if (threads.isEmpty()) {
            LinearLayout empty = Ui.card(this);
            empty.addView(Ui.label(this, "暂无短信", 17, Ui.TEXT, Gravity.START));
            empty.addView(Ui.description(this, "已配对设备收到的新短信会显示在这里。"),
                    Ui.top(this, 5));
            threadsContainer.addView(empty);
            return;
        }
        for (MessageStore.ThreadSummary thread : threads) {
            LinearLayout card = Ui.card(this);
            card.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
            LinearLayout top = Ui.row(this);
            TextView peer = Ui.label(this, thread.peer, 16, Ui.TEXT, Gravity.START);
            peer.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(peer, Ui.weight());
            if (thread.unread > 0) {
                TextView badge = Ui.label(this, String.valueOf(thread.unread), 11, Color.WHITE,
                        Gravity.CENTER);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                badge.setPadding(Ui.dp(this, 7), Ui.dp(this, 2), Ui.dp(this, 7), Ui.dp(this, 2));
                badge.setBackground(Ui.rounded(Ui.ACCENT, 10, 0, 0, this));
                top.addView(badge);
            }
            card.addView(top);
            String prefix = thread.outgoing ? "你：" : "";
            card.addView(Ui.label(this, prefix + thread.lastText, 13, Ui.MUTED, Gravity.START),
                    Ui.top(this, 4));
            card.addView(Ui.description(this, formatTime(thread.timestamp)), Ui.top(this, 4));
            card.setOnClickListener(ignored -> {
                messages.markRead(thread.peer);
                CallNotifier.clearMessage(this, thread.peer);
                Intent intent = new Intent(this, ConversationActivity.class)
                        .putExtra(ConversationActivity.EXTRA_PEER, thread.peer);
                startActivity(intent);
            });
            threadsContainer.addView(card, Ui.top(this, 8));
        }
    }

    private void refreshDevices() {
        if (devicesContainer == null) return;
        devicesContainer.removeAllViews();
        List<RemoteHost> values = hosts.hosts();
        if (values.isEmpty()) {
            LinearLayout empty = Ui.card(this);
            empty.addView(Ui.label(this, "尚未配对", 17, Ui.TEXT, Gravity.START));
            empty.addView(Ui.description(this, "在设备上打开 AirSIM 配对窗口，"
                    + "然后扫描或输入地址。"), Ui.top(this, 5));
            devicesContainer.addView(empty);
            return;
        }
        String activeId = hosts.activeId();
        for (RemoteHost host : values) {
            LinearLayout card = Ui.card(this);
            LinearLayout top = Ui.row(this);
            TextView name = Ui.label(this, host.displayName(), 17, Ui.TEXT, Gravity.START);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(name, Ui.weight());
            boolean active = host.agentId.equals(activeId);
            TextView badge = Ui.label(this, active ? "当前" : "待机", 11,
                    active ? Ui.ACCENT : Ui.MUTED, Gravity.END);
            top.addView(badge);
            card.addView(top);
            card.addView(Ui.label(this, host.modelLine().isEmpty()
                    ? host.addressLine() : host.modelLine() + "\n" + host.addressLine(),
                    12, Ui.MUTED, Gravity.START), Ui.top(this, 4));
            if (host.lastError != null && !host.lastError.isEmpty()) {
                card.addView(Ui.label(this, host.lastError, 12, Ui.WARNING, Gravity.START),
                        Ui.top(this, 4));
            }
            LinearLayout actions = Ui.row(this);
            if (!active) {
                TextView use = Ui.secondaryButton(this, "设为当前");
                use.setOnClickListener(ignored -> {
                    hosts.setActive(host.agentId);
                    RemoteConnectionService.start(this);
                    refreshDevices();
                    refreshHeader();
                });
                actions.addView(use, Ui.weightEnd(this));
            }
            TextView remove = Ui.dangerButton(this, "删除");
            remove.setOnClickListener(ignored -> confirmForget(host));
            actions.addView(remove, Ui.weightStart(this));
            card.addView(actions, Ui.top(this, 10));
            devicesContainer.addView(card, Ui.top(this, 10));
        }
    }

    private void refreshSettings() {
        if (settingsPermissions == null) return;
        settingsPermissions.removeAllViews();
        settingsPermissions.addView(permissionRow("麦克风", hasPermission(Manifest.permission.RECORD_AUDIO),
                "远程通话需要采集本机麦克风", () -> requestPermissions(
                        new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_AUDIO)));
        boolean notifications = android.os.Build.VERSION.SDK_INT < 33
                || hasPermission(Manifest.permission.POST_NOTIFICATIONS);
        settingsPermissions.addView(permissionRow("通知", notifications,
                "后台来电和短信提醒需要通知权限", this::openAppDetails), Ui.top(this, 16));
        boolean fullScreen = CallNotifier.canUseFullScreenIntent(this);
        settingsPermissions.addView(permissionRow("全屏来电", fullScreen,
                "Android 14 特殊访问；未开启时显示可操作横幅", this::openFullScreenSettings),
                Ui.top(this, 16));

        RemoteHost activeHost = hosts.active();
        LinearLayout modeCard = Ui.card(this);
        modeCard.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        modeCard.addView(Ui.overline(this, "连接模式"));
        modeCard.addView(Ui.label(this, activeHost == null ? "尚未配对"
                        : activeHost.relayPreferred() ? "Relay 公网"
                        : activeHost.lanPreferred() ? "仅局域网" : "自动：局域网优先，失败回退 Relay",
                14, Ui.TEXT, Gravity.START), Ui.top(this, 5));
        modeCard.addView(Ui.description(this, activeHost != null && activeHost.hasRelay()
                ? "Relay 使用主机已经配置的自建／Cloudflare Relay，不会在通话中切换。"
                : "主机尚未共享 Relay 凭据，只能使用局域网。"), Ui.top(this, 4));
        LinearLayout modeRow = Ui.row(this);
        String modeValue = activeHost == null ? "auto" : activeHost.connectionMode;
        TextView auto = Ui.secondaryButton(this, "自动");
        auto.setTextColor("auto".equals(modeValue) ? Ui.ACCENT : Ui.TEXT);
        auto.setOnClickListener(ignored -> setConnectionMode("auto"));
        modeRow.addView(auto, Ui.weightEnd(this));
        TextView lan = Ui.secondaryButton(this, "局域网");
        lan.setTextColor("lan".equals(modeValue) ? Ui.ACCENT : Ui.TEXT);
        lan.setOnClickListener(ignored -> setConnectionMode("lan"));
        modeRow.addView(lan, Ui.weightEnd(this));
        TextView relay = Ui.secondaryButton(this, "Relay");
        relay.setTextColor("relay".equals(modeValue) ? Ui.ACCENT : Ui.TEXT);
        relay.setEnabled(activeHost != null && activeHost.hasRelay());
        relay.setOnClickListener(ignored -> setConnectionMode("relay"));
        modeRow.addView(relay, Ui.weightStart(this));
        modeCard.addView(modeRow, Ui.top(this, 10));
        settingsPermissions.addView(modeCard, Ui.top(this, 16));

        LinearLayout themeCard = Ui.card(this);
        themeCard.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        themeCard.addView(Ui.overline(this, "外观"));
        themeCard.addView(Ui.label(this, "主题", 14, Ui.TEXT, Gravity.START), Ui.top(this, 5));
        themeCard.addView(Ui.description(this, "自适应跟随系统深色模式。"), Ui.top(this, 4));
        LinearLayout themeRow = Ui.row(this);
        String currentTheme = Ui.themeMode(this);
        TextView systemTheme = Ui.secondaryButton(this, "自适应");
        systemTheme.setTextColor(Ui.THEME_SYSTEM.equals(currentTheme) ? Ui.ACCENT : Ui.TEXT);
        systemTheme.setOnClickListener(ignored -> setTheme(Ui.THEME_SYSTEM));
        themeRow.addView(systemTheme, Ui.weightEnd(this));
        TextView lightTheme = Ui.secondaryButton(this, "浅色");
        lightTheme.setTextColor(Ui.THEME_LIGHT.equals(currentTheme) ? Ui.ACCENT : Ui.TEXT);
        lightTheme.setOnClickListener(ignored -> setTheme(Ui.THEME_LIGHT));
        themeRow.addView(lightTheme, Ui.weightEnd(this));
        TextView darkTheme = Ui.secondaryButton(this, "深色");
        darkTheme.setTextColor(Ui.THEME_DARK.equals(currentTheme) ? Ui.ACCENT : Ui.TEXT);
        darkTheme.setOnClickListener(ignored -> setTheme(Ui.THEME_DARK));
        themeRow.addView(darkTheme, Ui.weightStart(this));
        themeCard.addView(themeRow, Ui.top(this, 10));
        settingsPermissions.addView(themeCard, Ui.top(this, 16));

        LinearLayout service = Ui.card(this);
        service.addView(Ui.overline(this, "后台连接"));
        service.addView(Ui.label(this, RemoteState.connection == RemoteState.Connection.ONLINE
                ? "正在后台保持连接" : "后台连接未就绪", 15, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        service.addView(Ui.description(this, "Android 会显示一条低优先级常驻通知；"
                + "关闭通知权限不会停止通话，但锁屏来电提醒可能不可见。"), Ui.top(this, 5));
        TextView reconnect = Ui.secondaryButton(this, "重新启动后台连接");
        reconnect.setOnClickListener(ignored -> restartConnection());
        service.addView(reconnect, Ui.top(this, 10));
        settingsPermissions.addView(service, Ui.top(this, 16));
    }

    private View permissionRow(String title, boolean granted, String detail, Runnable action) {
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        LinearLayout top = Ui.row(this);
        top.addView(Ui.label(this, title, 15, Ui.TEXT, Gravity.START), Ui.weight());
        top.addView(Ui.label(this, granted ? "已允许" : "需要授权", 12,
                granted ? Ui.SUCCESS : Ui.WARNING, Gravity.END));
        card.addView(top);
        card.addView(Ui.description(this, detail), Ui.top(this, 4));
        if (!granted) {
            TextView button = Ui.secondaryButton(this, "去授权");
            button.setOnClickListener(ignored -> action.run());
            card.addView(button, Ui.top(this, 9));
        }
        return card;
    }

    private void startDial() {
        if (dialNumber == null || dialButton == null) return;
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            startActivity(new Intent(this, PairingActivity.class));
            return;
        }
        String number = dialNumber.getText().toString().trim();
        if (number.isEmpty()) {
            toast("请输入电话号码");
            return;
        }
        dialButton.setEnabled(false);
        dialButton.setText("正在拨号…");
        String operationId = UUID.randomUUID().toString().toLowerCase();
        boolean relay = shouldUseRelay(host);
        new Thread(() -> {
            String error = "";
            RelayApi.RelayCall relayCall = null;
            try {
                if (relay) {
                    relayCall = new RelayApi(host).dial(host.agentId, number);
                } else {
                    new AirSIMApi(host).dial(number, operationId, "");
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "拨号失败" : failure.getMessage();
            }
            String finalError = error;
            RelayApi.RelayCall finalRelayCall = relayCall;
            runOnUiThread(() -> {
                if (!finalError.isEmpty()) {
                    toast(finalError);
                    dialButton.setEnabled(true);
                    dialButton.setText("通过已配对设备拨号");
                    return;
                }
                String callId = "";
                if (finalRelayCall != null) {
                    RemoteState.publishRelayOutgoing(finalRelayCall, "dialing");
                    callId = finalRelayCall.callId;
                }
                Intent call = new Intent(this, CallActivity.class)
                        .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                        .putExtra(CallActivity.EXTRA_OPERATION_ID, operationId)
                        .putExtra(CallActivity.EXTRA_NUMBER, number)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (!callId.isEmpty()) call.putExtra(CallActivity.EXTRA_CALL_ID, callId);
                startActivity(call);
                dialButton.setEnabled(true);
                dialButton.setText("通过已配对设备拨号");
            });
        }, "airsim-dial").start();
    }

    private boolean shouldUseRelay(RemoteHost host) {
        if (host == null || !host.hasRelay()) return false;
        if (host.relayPreferred()) return true;
        if (host.lanPreferred()) return false;
        return RemoteState.connection != RemoteState.Connection.ONLINE
                || "relay".equals(RemoteState.transport);
    }

    private void setConnectionMode(String mode) {
        RemoteHost host = hosts.active();
        if (host == null) return;
        if (RemoteState.active != null) {
            toast("通话中不能切换连接模式");
            return;
        }
        if ("relay".equals(mode) && !host.hasRelay()) {
            toast("主机未共享 Relay 凭据");
            return;
        }
        host.connectionMode = mode;
        hosts.save(host);
        restartConnection();
        refreshSettings();
    }

    private void setTheme(String mode) {
        Ui.setThemeMode(this, mode);
        Ui.applyTheme(this);
        setContentView(buildShell());
        Ui.applySystemBarTheme(this);
        showPage(Page.SETTINGS);
    }

    private void restartConnection() {
        RemoteConnectionService.stop(this);
        handler.postDelayed(() -> {
            if (hosts.active() != null) RemoteConnectionService.start(this);
        }, 350);
        toast("正在重新连接");
    }

    private void openActiveCall() {
        RemoteHost host = hosts.active();
        if (host == null) return;
        RemoteState.ActiveCall active = RemoteState.active;
        if (active == null) return;
        startActivity(new Intent(this, CallActivity.class)
                .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                .putExtra(CallActivity.EXTRA_CALL_ID, active.id));
    }

    private void confirmForget() {
        RemoteHost host = hosts.active();
        if (host == null) return;
        confirmForget(host);
    }

    private void confirmForget(RemoteHost host) {
        new AlertDialog.Builder(this)
                .setTitle("删除配对？")
                .setMessage("将删除本机保存的 " + host.displayName()
                        + " 密钥，并停止后台连接。不会删除已配对设备上的数据。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (ignored, which) -> {
                    hosts.remove(host.agentId);
                    if (hosts.active() == null) {
                        RemoteConnectionService.stop(this);
                        RemoteState.setUnpaired();
                    } else {
                        RemoteConnectionService.start(this);
                    }
                    showPage(page);
                }).show();
    }

    private void requestInitialPermissions() {
        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
        if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && !hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
        }
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void openAppDetails() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException error) {
            toast("无法打开应用设置");
        }
    }

    private void openFullScreenSettings() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:" + getPackageName())));
            } else {
                openAppDetails();
            }
        } catch (RuntimeException error) {
            openAppDetails();
        }
    }

    private String activeStateText(RemoteState.ActiveCall active) {
        if (active.ringing()) return "已配对设备正在响铃，可直接接听或拒接";
        if (active.dialing()) return "正在呼叫运营商网络";
        if ("held".equals(active.state)) return "通话保持中";
        if (active.active()) return "双向音频通话中";
        return active.state;
    }

    private static String formatTime(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        try {
            return DateTimeFormatter.ofPattern("MM-dd HH:mm")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.parse(iso));
        } catch (Exception ignored) {
            return iso;
        }
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
            return "0.1.3";
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (hosts.active() != null) RemoteConnectionService.start(this);
        handler.removeCallbacks(refreshTask);
        handler.post(refreshTask);
        if (page == Page.SETTINGS) showPage(Page.SETTINGS);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refreshTask);
        super.onPause();
    }

    @Override public void onBackPressed() {
        if (page != Page.CALLS) {
            showPage(Page.CALLS);
        } else {
            super.onBackPressed();
        }
    }
}
