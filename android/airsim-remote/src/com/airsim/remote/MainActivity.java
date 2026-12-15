package com.airsim.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/** iOS-style remote client: calls, messages, paired hosts and settings. */
public final class MainActivity extends Activity {
    private enum Page { CALLS, MESSAGES, CONTACTS, DEVICES, SETTINGS }

    private static final int REQUEST_PERMISSIONS = 200;
    private static final int REQUEST_AUDIO = 201;
    private static final int REQUEST_IMPORT_CONTACTS = 202;
    private static final int REQUEST_EXPORT_LOG = 203;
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
    private ContactStore contactStore;
    private FrameLayout content;
    private LinearLayout bottomBar;
    private TextView subtitle;
    private View statusDot;
    private Page page = Page.CALLS;
    private final java.util.Map<Page, TextView> navItems = new java.util.LinkedHashMap<>();

    private TextView callsStatus;
    private TextView callsDetail;
    private Ui.BatteryView headerBatteryIcon;
    private TextView headerBatteryText;
    private LinearLayout activeCard;
    private TextView activeTitle;
    private TextView activeDetail;
    private TextView activeAction;
    private LinearLayout recentContainer;
    private TextView clearRecent;
    private TextView allTab;
    private TextView missedTab;
    private String callFilter = "all";
    private EditText dialNumber;
    private TextView dialButton;
    private LinearLayout simPickerRow;
    private java.util.List<TextView> simPickerButtons;
    private LinearLayout threadsContainer;
    private LinearLayout contactsContainer;
    private TextView contactsDesc;
    private LinearLayout contactForm;
    private EditText contactName;
    private EditText contactNumber;
    private List<JSONObject> contacts;
    private List<JSONObject> gatewayCallRecords;
    private boolean syncNoticeShown;
    private LinearLayout devicesContainer;
    private LinearLayout settingsPermissions;
    private TextView importButton;
    private TextView syncOnBtn;
    private TextView syncOffBtn;
    private boolean importing;
    private String lastMessagesSignature;
    private int lastRecentSignature = Integer.MIN_VALUE;
    private String openedIncomingCall = "";
    private int aboutTapCount;
    private long aboutLastTapAt;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.applyTheme(this);
        hosts = new HostStore(this);
        messages = new MessageStore(this);
        callHistory = new CallHistoryStore(this);
        contactStore = new ContactStore(this);
        configureWindow();
        setContentView(buildShell());
        Ui.applySystemBarTheme(this);
        showPage(Page.CALLS);
        requestInitialPermissions();
        // Refresh the system phone-account label/address (device name,
        // number) when system-dialer integration is on.
        if (SystemDialer.enabled(this)) SystemDialer.registerAccount(this);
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
        // 电量图标 + 百分比：图标紧贴百分比前面，不带“电量”二字；
        // 未知时两个都隐藏（见 refreshHeader）。
        headerBatteryIcon = new Ui.BatteryView(this);
        LinearLayout.LayoutParams headerBatteryIconParams = new LinearLayout.LayoutParams(
                Ui.dp(this, 25), Ui.dp(this, 12));
        headerBatteryIconParams.leftMargin = Ui.dp(this, 6);
        statusRow.addView(headerBatteryIcon, headerBatteryIconParams);
        headerBatteryText = Ui.label(this, "", 13, Ui.MUTED, Gravity.START);
        LinearLayout.LayoutParams headerBatteryTextParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerBatteryTextParams.leftMargin = Ui.dp(this, 4);
        statusRow.addView(headerBatteryText, headerBatteryTextParams);
        headerBatteryIcon.setVisibility(View.GONE);
        headerBatteryText.setVisibility(View.GONE);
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
        addNav(Page.CONTACTS, "联系人", "ic_nav_contacts");
        addNav(Page.MESSAGES, "短信", "ic_nav_message");
        addNav(Page.DEVICES, "设备", "ic_nav_bluetooth");
        addNav(Page.SETTINGS, "设置", "ic_nav_settings");
        root.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 72)));
        // Keyboard inset goes on the content area, not the root, so the
        // bottom navigation bar stays put under the keyboard instead of
        // riding up above it (see Ui.applySystemBarsAboveBottomBar).
        Ui.applySystemBarsAboveBottomBar(this, root, content, bottomBar);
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
        clearRecent = null;
        allTab = null;
        missedTab = null;
        dialNumber = null;
        dialButton = null;
        threadsContainer = null;
        contactsContainer = null;
        contactForm = null;
        contactName = null;
        contactNumber = null;
        devicesContainer = null;
        settingsPermissions = null;
        View view = switch (target) {
            case CALLS -> callsPage();
            case MESSAGES -> messagesPage();
            case CONTACTS -> contactsPage();
            case DEVICES -> devicesPage();
            case SETTINGS -> settingsPage();
        };
        content.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (target == Page.CALLS) {
            lastRecentSignature = Integer.MIN_VALUE;
            refreshSimPicker();
            fetchGatewayCalls();
        } else if (target == Page.MESSAGES) {
            lastMessagesSignature = null;
            refreshMessages();
        } else if (target == Page.CONTACTS) {
            loadContacts();
        } else if (target == Page.DEVICES) {
            refreshDevices();
        } else if (target == Page.SETTINGS) {
            refreshSettings();
            // v31: 打开设置页时也跑一次网关检测——之前只在通话/联系人页
            // 检测，NOT_OURS 时同步开关不会自动翻到关，仍显示开。检测
            // 在后台跑，NOT_OURS 时 applySyncAutoOff 会把开关翻到关。
            RemoteHost host = hosts.active();
            if (host != null && Ui.webSyncEnabled(this)) {
                new Thread(() -> checkGatewayAndAutoOffSync(host),
                        "airsim-settings-gateway-check").start();
            }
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
        simPickerRow = Ui.row(this);
        simPickerButtons = new java.util.ArrayList<>();
        dial.addView(simPickerRow, Ui.top(this, 10));
        dialButton = Ui.primaryButton(this, dialButtonLabel(), Ui.BLUE);
        dialButton.setOnClickListener(ignored -> startDial());
        dial.addView(dialButton, Ui.top(this, 12));
        dial.addView(Ui.description(this, "通话由已配对设备的运营商 SIM 完成；"
                + "音频走同一 Wi-Fi 的 VoWLAN。"), Ui.top(this, 8));
        root.addView(dial, Ui.top(this, 10));
        refreshSimPicker();

        // 通话记录标题行：左侧标题，右侧“清空”一键清除全部记录。
        LinearLayout recentHeader = Ui.row(this);
        recentHeader.addView(Ui.sectionTitle(this, "通话记录"), Ui.weight());
        clearRecent = Ui.label(this, "清空", 14, Ui.DANGER, Gravity.END);
        clearRecent.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        clearRecent.setBackground(Ui.rounded(0, 8, Ui.DANGER, 1, this));
        clearRecent.setClickable(true);
        clearRecent.setFocusable(true);
        clearRecent.setOnClickListener(ignored -> {
            callHistory.clear();
            lastRecentSignature = Integer.MIN_VALUE;
            refreshCalls();
            toast("已清空通话记录");
            // 同步开启时，网页电话那边的记录也一起清掉，两边保持一致。
            if (Ui.webSyncEnabled(this)) {
                RemoteHost host = hosts.active();
                if (host != null) {
                    new Thread(() -> {
                        try {
                            WebApi.clearCalls(host);
                        } catch (Exception failure) {}
                    }, "airsim-clear-calls").start();
                }
            }
        });
        recentHeader.addView(clearRecent);
        root.addView(recentHeader, Ui.top(this, 22));
        // 通话记录 tab：全部 / 未接（仿网页电话）。
        LinearLayout tabs = Ui.row(this);
        allTab = tabPill("全部", "all".equals(callFilter));
        allTab.setOnClickListener(ignored -> setCallFilter("all"));
        tabs.addView(allTab);
        missedTab = tabPill("未接", "missed".equals(callFilter));
        missedTab.setOnClickListener(ignored -> setCallFilter("missed"));
        LinearLayout.LayoutParams missedParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        missedParams.leftMargin = Ui.dp(this, 8);
        tabs.addView(missedTab, missedParams);
        root.addView(tabs, Ui.top(this, 12));
        recentContainer = new LinearLayout(this);
        recentContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(recentContainer, Ui.top(this, 8));
        return Ui.scroll(this, root);
    }

    /** 通话记录 tab 胶囊：选中蓝底白字，未选中灰底黑字。 */
    private TextView tabPill(String text, boolean selected) {
        TextView pill = Ui.label(this, text, 14, selected ? Color.WHITE : Ui.TEXT, Gravity.CENTER);
        pill.setBackground(Ui.rounded(selected ? Ui.ACCENT : Ui.SURFACE_HIGH, 20, 0, 0, this));
        pill.setPadding(Ui.dp(this, 18), Ui.dp(this, 7), Ui.dp(this, 18), Ui.dp(this, 7));
        pill.setClickable(true);
        pill.setFocusable(true);
        return pill;
    }

    private void setCallFilter(String filter) {
        if (filter.equals(callFilter)) return;
        callFilter = filter;
        refreshCallTabs();
        lastRecentSignature = Integer.MIN_VALUE;
        refreshCalls();
    }

    private void refreshCallTabs() {
        if (allTab == null || missedTab == null) return;
        boolean all = "all".equals(callFilter);
        allTab.setBackground(Ui.rounded(all ? Ui.ACCENT : Ui.SURFACE_HIGH, 20, 0, 0, this));
        allTab.setTextColor(all ? Color.WHITE : Ui.TEXT);
        missedTab.setBackground(Ui.rounded(!all ? Ui.ACCENT : Ui.SURFACE_HIGH, 20, 0, 0, this));
        missedTab.setTextColor(!all ? Color.WHITE : Ui.TEXT);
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
        // 悬浮“+”新建短信：盖在列表右下角，点开先输收件人号码，再进会话页发。
        FrameLayout page = new FrameLayout(this);
        page.addView(Ui.scroll(this, root), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView fab = Ui.fabButton(this);
        FrameLayout.LayoutParams fabParams = new FrameLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56), Gravity.END | Gravity.BOTTOM);
        fabParams.rightMargin = Ui.dp(this, 20);
        fabParams.bottomMargin = Ui.dp(this, 20);
        fab.setOnClickListener(ignored -> newMessage());
        page.addView(fab, fabParams);
        return page;
    }

    /** 新建短信：打开新短信页（收件人 + 内容 + 发送），卡槽选择不要。 */
    private void newMessage() {
        startActivity(new Intent(this, NewMessageActivity.class));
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

        // 网页电话同步卡片（原先在 settingsPermissions 里，现挪到这里，
        // 位于手机通讯录之后、UI优化之前；开/关状态由 refreshSyncToggle 刷新）。
        root.addView(buildSyncCard(), Ui.top(this, 18));

        // UI优化卡片（和“关于”一样有框）：简单注明优化内容，底部保留两个链接
        LinearLayout uiCard = Ui.card(this);
        uiCard.addView(Ui.overline(this, "UI优化"));
        uiCard.addView(Ui.label(this, "MIUI 风格界面", 17, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        uiCard.addView(Ui.description(this, "自适应深浅色主题、圆形拨号盘、通话记录双 tab、"
                + "联系人同步、短信新建、Lino 风格黑底图标。"), Ui.top(this, 5));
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
        LinearLayout about = Ui.card(this);
        about.addView(Ui.overline(this, "关于"));
        about.addView(Ui.label(this, "AirSIM 远程客户端", 17, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        about.addView(Ui.description(this, "版本 " + versionName()
                + " · 通过 VoWLAN 控制已配对设备\n"
                + "不承载 SIM、不读取本机短信、不替代紧急呼叫。"), Ui.top(this, 5));
        about.setClickable(true);
        about.setFocusable(true);
        about.setOnClickListener(ignored -> onAboutTapped());
        root.addView(about, Ui.top(this, 18));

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
            headerBatteryIcon.setVisibility(View.GONE);
            headerBatteryText.setVisibility(View.GONE);
            return;
        }
        // While the first probe of a new process is still running the live
        // state is UNPAIRED; a fresh last probe stands in for it (iOS-style)
        // so reopening the app does not flash "离线". A real failure sets
        // OFFLINE and is never masked by the cache.
        boolean liveOnline = RemoteState.connection == RemoteState.Connection.ONLINE;
        boolean cachedOnline = !liveOnline
                && RemoteState.connection == RemoteState.Connection.UNPAIRED
                && host.lastOnlineFresh();
        boolean effectiveOnline = liveOnline || cachedOnline;
        int color = effectiveOnline ? Ui.SUCCESS
                : RemoteState.connection == RemoteState.Connection.CONNECTING
                        ? Ui.WARNING : Ui.DANGER;
        statusDot.setBackground(Ui.rounded(color, 7, 0, 0, this));
        String text;
        boolean showBattery = false;
        if (active != null && active.ringing()) text = "来电 · " + active.title();
        else if (active != null) text = "通话中 · " + active.title();
        else if (effectiveOnline) {
            boolean relay = cachedOnline ? "relay".equals(host.lastTransport)
                    : "relay".equals(RemoteState.transport);
            text = host.displayName() + (relay ? " · Relay 在线" : " · VoWLAN 在线");
            showBattery = true;
        } else if (RemoteState.connection == RemoteState.Connection.CONNECTING) {
            text = "正在连接 " + host.displayName();
        } else {
            text = host.displayName() + " · 离线";
        }
        subtitle.setText(text);
        // 电量图标 + 百分比只在在线时显示，未知时隐藏（图标在百分比前面）。
        String batteryText = showBattery ? host.batteryPercentText() : null;
        if (batteryText != null) {
            headerBatteryIcon.setVisibility(View.VISIBLE);
            headerBatteryIcon.setLevel(host.batteryPercent, host.batteryCharging);
            headerBatteryText.setVisibility(View.VISIBLE);
            headerBatteryText.setText(batteryText);
        } else {
            headerBatteryIcon.setVisibility(View.GONE);
            headerBatteryText.setVisibility(View.GONE);
        }
        // v47: with the managed account enabled the system incoming
        // UI owns the call; auto-opening the in-app page here (a
        // leftover from the v38 self-managed mode) double-popped
        // both interfaces. Only pop the app page when system
        // dialer is off / account not enabled (fallback UI).
        if (active != null && active.ringing() && !active.id.equals(openedIncomingCall)) {
            openedIncomingCall = active.id;
            if (SystemDialer.active(this)) {
                DebugLog.log(this, "incoming",
                        "app incoming UI suppressed (system UI owns call)"
                        + " number=" + DebugLog.mask(active.number));
            } else {
                DebugLog.log(this, "incoming",
                        "app incoming UI shown number="
                        + DebugLog.mask(active.number));
                startActivity(new Intent(this, CallActivity.class)
                        .putExtra(CallActivity.EXTRA_HOST_ID, host.agentId)
                        .putExtra(CallActivity.EXTRA_CALL_ID, active.id));
            }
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
            boolean liveOnline = RemoteState.connection == RemoteState.Connection.ONLINE;
            boolean cachedOnline = !liveOnline
                    && RemoteState.connection == RemoteState.Connection.UNPAIRED
                    && host.lastOnlineFresh();
            boolean online = liveOnline || cachedOnline;
            boolean relay = cachedOnline ? "relay".equals(host.lastTransport)
                    : "relay".equals(RemoteState.transport);
            callsStatus.setText(online
                    ? (relay ? "Relay 已连接" : "VoWLAN 在线")
                    : "离线");
            callsStatus.setTextColor(online ? Ui.SUCCESS : Ui.DANGER);
            // 本机号码显示在连接卡片的地址下方；读不到显示「未识别号码」。
            callsDetail.setText(host.displayName() + "  "
                    + (relay
                    ? (host.relayUrl == null ? "Relay" : host.relayUrl)
                    : host.addressLine())
                    + "\n本机号码 " + host.phoneLine()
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
            List<JSONObject> all = callHistory.recent();
            List<JSONObject> records = new java.util.ArrayList<>(all);
            // 同步开启且是我们的网关时，把网页电话的通话记录也并进来。
            if (Ui.webSyncEnabled(this) && gatewayCallRecords != null) {
                long cleared = callHistory.clearedAt();
                for (JSONObject gateway : gatewayCallRecords) {
                    long time = recordTime(gateway);
                    if (cleared > 0 && time > 0 && time <= cleared) continue;
                    boolean duplicate = false;
                    for (JSONObject record : records) {
                        if (record.optString("number", "").equals(gateway.optString("number", ""))
                                && recordTime(record) == time) {
                            duplicate = true;
                            break;
                        }
                    }
                    if (!duplicate) records.add(gateway);
                }
                records.sort((left, right) -> Long.compare(recordTime(right), recordTime(left)));
            }
            List<JSONObject> shown = new java.util.ArrayList<>();
            for (JSONObject record : records) {
                if ("missed".equals(callFilter) && !record.optBoolean("missed", false)) continue;
                shown.add(record);
            }
            int signature = shown.toString().hashCode();
            if (signature != lastRecentSignature) {
                lastRecentSignature = signature;
                recentContainer.removeAllViews();
                if (shown.isEmpty()) {
                    recentContainer.addView(Ui.description(this,
                            "missed".equals(callFilter) ? "暂无未接来电" : "暂无通话记录"));
                } else {
                    for (JSONObject record : shown) recentContainer.addView(callRow(record),
                            Ui.top(this, 6));
                }
            }
            // 没有任何记录时隐藏“清空”。
            if (clearRecent != null) {
                clearRecent.setVisibility(all.isEmpty()
                        && (gatewayCallRecords == null || gatewayCallRecords.isEmpty())
                        ? View.GONE : View.VISIBLE);
            }
        }
    }

    /** 拉取网页电话的通话记录（网关 /api/calls），供通话记录页合并显示。
     *  只在打开通话页时拉一次，平时用缓存，避免 1.5 秒轮询刷网关。 */
    private void fetchGatewayCalls() {
        if (!Ui.webSyncEnabled(this)) {
            gatewayCallRecords = null;
            return;
        }
        RemoteHost host = hosts.active();
        if (host == null) {
            gatewayCallRecords = null;
            return;
        }
        new Thread(() -> {
            WebApi.Gateway gate = checkGatewayAndAutoOffSync(host);
            if (gate != WebApi.Gateway.OURS) {
                runOnUiThread(() -> {
                    gatewayCallRecords = null;
                    maybeShowSyncNotice(gate);
                });
                return;
            }
            List<JSONObject> fetched;
            try {
                fetched = WebApi.gatewayCalls(host);
            } catch (Exception failure) {
                return;
            }
            runOnUiThread(() -> {
                gatewayCallRecords = fetched;
                lastRecentSignature = Integer.MIN_VALUE;
                refreshCalls();
            });
        }, "airsim-gateway-calls").start();
    }

    /** True when contacts live on the gateway: sync is on and the
     *  paired host runs the Lino gateway. Anything else (sync off,
     *  not our gateway, unreachable, no host) uses the phone's own
     *  address book. Does network I/O: call on a background thread. */
    private boolean useGatewayContacts(RemoteHost host) {
        return host != null && Ui.webSyncEnabled(this)
                && checkGatewayAndAutoOffSync(host) == WebApi.Gateway.OURS;
    }

    /** Runs the gateway check and, when the paired host answers but is
     *  not our Lino gateway, turns web-phone sync off (persisted).
     *  The toggle flips off as soon as a NOT_OURS verdict is observed.
     *  UNREACHABLE never turns sync off (the gateway may be ours but
     *  unreachable right now, e.g. Relay mode), and sync is never
     *  turned back on automatically. Call on a background thread;
     *  the Settings toggle refresh posts to the main thread.
     *  Returns the verdict. */
    private WebApi.Gateway checkGatewayAndAutoOffSync(RemoteHost host) {
        WebApi.Gateway gate = WebApi.checkGateway(host);
        if (gate == WebApi.Gateway.NOT_OURS) applySyncAutoOff();
        return gate;
    }

    private void applySyncAutoOff() {
        if (!Ui.webSyncEnabled(this)) return;
        Ui.setWebSyncEnabled(this, false);
        runOnUiThread(() -> {
            gatewayCallRecords = null;
            if (page == Page.SETTINGS) {
                refreshSyncToggle();
                refreshSettings();
            }
        });
    }

    /** The contacts page line: merged (gateway + local) vs the phone's own. */
    private void setContactsDesc(boolean gateway) {
        if (contactsDesc == null) return;
        contactsDesc.setText(gateway
                ? "网关通讯录与本机联系人一起显示；网关联系人与网页电话同步。"
                : "联系人保存在本机，不与网页电话同步。");
    }
    private static long recordTime(JSONObject record) {
        long end = parseIsoMillis(record.optString("ended_at", ""));
        long updated = parseIsoMillis(record.optString("updated_at", ""));
        long start = parseIsoMillis(record.optString("started_at", ""));
        return Math.max(end, Math.max(updated, start));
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
        boolean incoming = "incoming".equals(record.optString("direction"));
        boolean missed = record.optBoolean("missed", false);
        // 第一行：号码（未接红色）+ 右侧通话时间（仿网页电话：今天 HH:mm，昨天，MM-dd）。
        LinearLayout top = Ui.row(this);
        TextView number = Ui.label(this, record.optString("number", "未知号码"), 16,
                missed ? Ui.DANGER : Ui.TEXT, Gravity.START);
        number.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(number, Ui.weight());
        TextView time = Ui.label(this, fmtCallTime(record.optString("ended_at",
                record.optString("updated_at", record.optString("started_at", "")))),
                12, Ui.MUTED, Gravity.END);
        top.addView(time);
        card.addView(top);
        // 第二行：箭头（↙ 呼入 / ↗ 呼出，未接红色）+ 状态（呼入/呼出 + 时长，未接红色）。
        LinearLayout sub = Ui.row(this);
        TextView arrow = Ui.label(this, incoming ? "↙" : "↗", 13,
                missed ? Ui.DANGER : Ui.MUTED, Gravity.START);
        sub.addView(arrow);
        TextView status = Ui.label(this, callStatusText(record), 13,
                missed ? Ui.DANGER : Ui.MUTED, Gravity.START);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.leftMargin = Ui.dp(this, 4);
        sub.addView(status, statusParams);
        card.addView(sub, Ui.top(this, 3));
        card.setOnClickListener(ignored -> {
            if (dialNumber != null) dialNumber.setText(record.optString("number", ""));
        });
        // 长按弹出网页电话同款底部菜单（复制号码 / 联系人 / 黑名单 / 删除）。
        card.setOnLongClickListener(ignored -> {
            openCallMenu(record);
            return true;
        });
        return card;
    }

    /** 单条通话记录的长按菜单，和网页电话 openCallMenu 一样。 */
    private void openCallMenu(JSONObject record) {
        String number = record.optString("number", "");
        java.util.List<Ui.SheetItem> items = new java.util.ArrayList<>();
        if (!number.isEmpty() && !"未知号码".equals(number)) {
            items.add(new Ui.SheetItem("复制号码", false, () -> {
                ClipboardManager clipboard = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("number", number));
                }
                toast("号码已复制");
            }));
            items.add(new Ui.SheetItem("新建联系人", false, () -> promptNewContact(number)));
            items.add(new Ui.SheetItem("加入已有联系人", false, () -> addToExistingContact(number)));
            items.add(new Ui.SheetItem("加入黑名单", false, () -> confirmBlock(number)));
        }
        items.add(new Ui.SheetItem("删除这条记录", true, () -> {
            Ui.confirmDialog(this, "删除这条通话记录？",
                    "将删除 " + number + " 的这条通话记录。", "删除", () -> {
                        String id = record.optString("id", "");
                        if (id.startsWith("gw-")) {
                            // 同步来的记录：网关日志和 APP 显示一起删。
                            deleteGatewayCall(record, number);
                        } else {
                            callHistory.remove(id);
                            lastRecentSignature = Integer.MIN_VALUE;
                            refreshCalls();
                            toast("已删除 " + number);
                        }
                    });
        }));
        Ui.sheetDialog(this, number.isEmpty() ? "未知号码" : number, items);
    }

    /** 删一条同步来的通话记录：先删网关日志，再从 APP 里去掉。 */
    private void deleteGatewayCall(JSONObject record, String number) {
        long time = record.optLong("gw_t", 0);
        RemoteHost host = hosts.active();
        if (host == null || time <= 0) {
            toast("删除失败");
            return;
        }
        new Thread(() -> {
            try {
                WebApi.deleteCall(host, time, number);
            } catch (Exception failure) {
                runOnUiThread(() -> toast("删除失败，请重试"));
                return;
            }
            runOnUiThread(() -> {
                if (gatewayCallRecords != null) {
                    String id = record.optString("id", "");
                    for (int index = 0; index < gatewayCallRecords.size(); index++) {
                        if (id.equals(gatewayCallRecords.get(index).optString("id", ""))) {
                            gatewayCallRecords.remove(index);
                            break;
                        }
                    }
                }
                lastRecentSignature = Integer.MIN_VALUE;
                refreshCalls();
                toast("已删除 " + number);
            });
        }, "airsim-delete-call").start();
    }

    /** 新建联系人：输名字。网关是我们的就存网关通讯录（和网页电话
     *  双向同步），否则存本机通讯录。 */
    private void promptNewContact(String number) {
        Ui.inputDialog(this, "新建联系人", "姓名", android.text.InputType.TYPE_CLASS_TEXT,
                "姓名不能为空", name -> new Thread(() -> {
                    RemoteHost host = hosts.active();
                    if (useGatewayContacts(host)) {
                        try {
                            WebApi.addContact(host, name, number);
                        } catch (Exception failure) {
                            runOnUiThread(() -> toast("保存失败，请重试"));
                            return;
                        }
                    } else {
                        contactStore.add(name, number);
                    }
                    runOnUiThread(() -> toast("已保存到通讯录"));
                }, "airsim-contact-add").start());
    }

    /** 加入已有联系人：按当前通讯录列名字（同步开且是我们的网关时，
     *  列出网关 + 本机合并后的联系人），点一个就把号码加进那条联系人
     *  自己的通讯录（网关的走网关，本机的走本地）。 */
    private void addToExistingContact(String number) {
        new Thread(() -> {
            RemoteHost host = hosts.active();
            List<JSONObject> list;
            boolean syncOn = Ui.webSyncEnabled(this);
            WebApi.Gateway gate = null;
            if (host != null && syncOn) {
                gate = checkGatewayAndAutoOffSync(host);
            }
            if (gate == WebApi.Gateway.OURS) {
                try {
                    list = mergeContacts(WebApi.contacts(host), contactStore.list());
                } catch (Exception failure) {
                    runOnUiThread(() -> toast("无法读取联系人，请重试"));
                    return;
                }
            } else {
                list = contactStore.list();
                for (JSONObject contact : list) tagContactSource(contact, "local");
            }
            if (list.isEmpty()) {
                runOnUiThread(() -> toast("暂无联系人，先新建一个"));
                return;
            }
            runOnUiThread(() -> {
                java.util.List<Ui.SheetItem> items = new java.util.ArrayList<>();
                for (JSONObject contact : ContactUtil.sort(list)) {
                    String name = contact.optString("name", "");
                    boolean fromGateway = "gateway".equals(contact.optString("source", ""));
                    items.add(new Ui.SheetItem(name, false, () -> new Thread(() -> {
                        RemoteHost h = hosts.active();
                        if (fromGateway && h == null) {
                            runOnUiThread(() -> toast("加入失败，请重试"));
                            return;
                        }
                        if (fromGateway) {
                            try {
                                WebApi.addContact(h, name, number);
                            } catch (Exception failure) {
                                runOnUiThread(() -> toast("加入失败，请重试"));
                                return;
                            }
                        } else {
                            contactStore.add(name, number);
                        }
                        runOnUiThread(() -> toast("已加入「" + name + "」"));
                    }, "airsim-contact-add").start()));
                }
                Ui.sheetDialog(this, "把 " + number + " 加入", items);
            });
        }, "airsim-contacts-load").start();
    }

    /** 加入黑名单（和网页电话一样：已在黑名单、顺带开启拦截都会明说）。 */
    private void confirmBlock(String number) {
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            return;
        }
        Ui.confirmDialog(this, "加入黑名单？", "将 " + number + " 加入黑名单。",
                "加入", () -> new Thread(() -> {
                    try {
                        JSONObject result = WebApi.blockAdd(host, number);
                        runOnUiThread(() -> {
                            if (result.optBoolean("already", false)) {
                                toast("该号码已在黑名单中");
                            } else if (result.optBoolean("turned_on", false)) {
                                toast("已加入黑名单，并已开启来电拦截");
                            } else {
                                toast("已加入黑名单");
                            }
                        });
                    } catch (Exception failure) {
                        runOnUiThread(() -> toast("加入失败"));
                    }
                }, "airsim-block-add").start());
    }

    /** 通话状态文案：呼入/呼出（已接通的再加时长），未接的红色显示；
     *  转语音信箱 / 已拦截除外。 */
    private static String callStatusText(JSONObject record) {
        boolean incoming = "incoming".equals(record.optString("direction"));
        if ("voicemail".equals(record.optString("state"))) return "转语音信箱";
        if ("blocked".equals(record.optString("state"))) return "已拦截";
        String word = incoming ? "呼入" : "呼出";
        long seconds = callDurationSeconds(record);
        return seconds > 0 ? word + " " + fmtDuration(seconds) : word;
    }

    private static long callDurationSeconds(JSONObject record) {
        long start = parseIsoMillis(record.optString("started_at", ""));
        long end = parseIsoMillis(record.optString("ended_at",
                record.optString("updated_at", "")));
        if (start <= 0 || end <= start) return 0;
        return (end - start) / 1000;
    }

    private static long parseIsoMillis(String iso) {
        if (iso == null || iso.isEmpty()) return 0;
        try {
            return Instant.parse(iso).toEpochMilli();
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** 时长：mm:ss，超 1 小时 h:mm:ss（仿网页电话 fmtClock）。 */
    private static String fmtDuration(long seconds) {
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long rest = seconds % 60;
        if (hours > 0) {
            return hours + ":" + (minutes < 10 ? "0" : "") + minutes + ":"
                    + (rest < 10 ? "0" : "") + rest;
        }
        return (minutes < 10 ? "0" : "") + minutes + ":" + (rest < 10 ? "0" : "") + rest;
    }

    /** 通话时间（仿网页电话 fmtCallTime）：今天 HH:mm，昨天，MM-dd，往年 yyyy-MM-dd。 */
    private static String fmtCallTime(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        try {
            ZonedDateTime time = Instant.parse(iso).atZone(ZoneId.systemDefault());
            LocalDate today = LocalDate.now();
            LocalDate date = time.toLocalDate();
            if (date.equals(today)) return time.format(DateTimeFormatter.ofPattern("HH:mm"));
            if (date.equals(today.minusDays(1))) return "昨天";
            if (date.getYear() == today.getYear()) {
                return time.format(DateTimeFormatter.ofPattern("MM-dd"));
            }
            return time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        } catch (Exception ignored) {
            return iso;
        }
    }

    private View contactsPage() {
        LinearLayout root = Ui.pageRoot(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.title(this, "联系人"), Ui.weight());
        TextView refresh = Ui.secondaryButton(this, "刷新");
        refresh.setOnClickListener(ignored -> loadContacts());
        head.addView(refresh);
        root.addView(head);
        contactsDesc = Ui.description(this, "联系人与网页电话共用网关通讯录，两边同步。");
        root.addView(contactsDesc, Ui.top(this, 6));
        // 添加联系人表单（默认隐藏，点 + 展开；仿网页电话的 ctForm）。
        contactForm = new LinearLayout(this);
        contactForm.setOrientation(LinearLayout.VERTICAL);
        contactForm.setVisibility(View.GONE);
        LinearLayout formCard = Ui.card(this);
        contactName = Ui.input(this, "姓名", android.text.InputType.TYPE_CLASS_TEXT);
        formCard.addView(contactName);
        contactNumber = Ui.input(this, "号码", android.text.InputType.TYPE_CLASS_PHONE);
        formCard.addView(contactNumber, Ui.top(this, 8));
        LinearLayout formBtns = Ui.row(this);
        TextView save = Ui.primaryButton(this, "保存", Ui.ACCENT);
        save.setOnClickListener(ignored -> saveContact());
        formBtns.addView(save, Ui.weightEnd(this));
        TextView cancel = Ui.secondaryButton(this, "取消");
        cancel.setOnClickListener(ignored -> contactForm.setVisibility(View.GONE));
        formBtns.addView(cancel, Ui.weightStart(this));
        formCard.addView(formBtns, Ui.top(this, 10));
        contactForm.addView(formCard);
        root.addView(contactForm, Ui.top(this, 12));
        contactsContainer = new LinearLayout(this);
        contactsContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(contactsContainer, Ui.top(this, 8));
        FrameLayout page = new FrameLayout(this);
        page.addView(Ui.scroll(this, root), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView fab = Ui.fabButton(this);
        FrameLayout.LayoutParams fabParams = new FrameLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56), Gravity.END | Gravity.BOTTOM);
        fabParams.rightMargin = Ui.dp(this, 20);
        fabParams.bottomMargin = Ui.dp(this, 20);
        fab.setOnClickListener(ignored -> {
            if (contactForm == null) return;
            boolean showing = contactForm.getVisibility() == View.VISIBLE;
            contactForm.setVisibility(showing ? View.GONE : View.VISIBLE);
            if (!showing && contactName != null) contactName.requestFocus();
        });
        page.addView(fab, fabParams);
        return page;
    }

    /** Merges gateway + local contacts for display: a number that is in
     *  both is kept on the gateway entry only (the gateway wins, mirroring
     *  the "a number belongs to one contact" rule) and dropped from the
     *  local entry; a local entry left with no numbers is dropped.
     *  Each entry is tagged with its source ("gateway"/"local") for the
     *  row pill and for delete routing. Local entries are display-only —
     *  they are never uploaded to the gateway here. */
    private static java.util.List<JSONObject> mergeContacts(
            java.util.List<JSONObject> gateway, java.util.List<JSONObject> local) {
        java.util.List<JSONObject> result = new java.util.ArrayList<>();
        java.util.Set<String> gatewayNumbers = new java.util.HashSet<>();
        for (JSONObject contact : gateway) {
            for (String number : ContactUtil.numbers(contact)) gatewayNumbers.add(number);
            tagContactSource(contact, "gateway");
            result.add(contact);
        }
        for (JSONObject contact : local) {
            java.util.List<String> kept = new java.util.ArrayList<>();
            for (String number : ContactUtil.numbers(contact)) {
                if (!gatewayNumbers.contains(number)) kept.add(number);
            }
            if (kept.isEmpty()) continue;
            try {
                contact.put("numbers", new org.json.JSONArray(kept));
            } catch (Exception ignored) {}
            tagContactSource(contact, "local");
            result.add(contact);
        }
        return result;
    }

    private static void tagContactSource(JSONObject contact, String source) {
        try { contact.put("source", source); } catch (Exception ignored) {}
    }

    /** Loads the contacts page: the gateway's address book when sync
     *  is on and the paired host runs the Lino gateway, otherwise the
     *  phone's own address book (saved locally). */
    private void loadContacts() {
        if (contactsContainer == null) return;
        showContactsState("正在加载…", null);
        new Thread(() -> {
            RemoteHost host = hosts.active();
            boolean syncOn = Ui.webSyncEnabled(this);
            WebApi.Gateway gate = null;
            if (host != null && syncOn) {
                gate = checkGatewayAndAutoOffSync(host);
            }
            if (gate == WebApi.Gateway.OURS) {
                List<JSONObject> list;
                try {
                    // Merged view: gateway contacts plus the local ones
                    // (local contacts are display-only, never uploaded).
                    list = mergeContacts(WebApi.contacts(host), contactStore.list());
                } catch (Exception failure) {
                    runOnUiThread(() -> showContactsState("加载失败", "无法读取网关通讯录，请重试。"));
                    return;
                }
                List<JSONObject> sorted = ContactUtil.sort(list);
                runOnUiThread(() -> {
                    setContactsDesc(true);
                    contacts = sorted;
                    renderContacts();
                });
                return;
            }
            // Local address book (sync off, not our gateway, unreachable,
            // or nothing paired): still show the one-time sync notice
            // when a gateway is paired but is not ours.
            if (gate != null) {
                final WebApi.Gateway shown = gate;
                runOnUiThread(() -> maybeShowSyncNotice(shown));
            }
            List<JSONObject> local = contactStore.list();
            for (JSONObject contact : local) tagContactSource(contact, "local");
            List<JSONObject> sorted = ContactUtil.sort(local);
            runOnUiThread(() -> {
                setContactsDesc(false);
                contacts = sorted;
                renderContacts();
            });
        }, "airsim-contacts").start();
    }

    /** 联系人页的状态卡（加载中 / 空 / 关闭 / 失败）。 */
    private void showContactsState(String title, String detail) {
        if (contactsContainer == null) return;
        contactsContainer.removeAllViews();
        LinearLayout card = Ui.card(this);
        card.addView(Ui.label(this, title, 17, Ui.TEXT, Gravity.START));
        if (detail != null && !detail.isEmpty()) {
            card.addView(Ui.description(this, detail), Ui.top(this, 5));
        }
        contactsContainer.addView(card);
    }

    /** 不是我们的网关时弹一次提示（每个会话只弹一次，不反复打扰）。 */
    private void maybeShowSyncNotice(WebApi.Gateway gate) {
        if (syncNoticeShown) return;
        if (gate == WebApi.Gateway.UNREACHABLE && isRelay()) return;
        if (gate == WebApi.Gateway.OURS) return;
        syncNoticeShown = true;
        if (gate == WebApi.Gateway.NOT_OURS) {
            showSyncOffDialog("同步已关闭",
                    "当前网关不是 Lino 通话网关，已自动关闭网页电话同步；APP 功能正常使用，本地联系人和通话记录不受影响。");
        } else {
            showSyncOffDialog("同步功能无法使用",
                    "当前网关不是 Lino 通话网关，APP 功能正常使用，同步功能无法使用。");
        }
    }

    /** v32: 同步不可用弹窗（带“关闭同步”按钮）。点“关闭同步”就把
     *  网页电话同步开关关掉并刷新开关状态；点“知道了”只关弹窗。 */
    private void showSyncOffDialog(String title, String message) {
        Ui.syncOffDialog(this, title, message, () -> {
            Ui.setWebSyncEnabled(this, false);
            gatewayCallRecords = null;
            refreshSyncToggle();
            if (page == Page.SETTINGS) refreshSettings();
            toast("已关闭网页电话同步");
        });
    }

    private boolean isRelay() {
        return "relay".equals(RemoteState.transport);
    }

    /** 联系人列表：按拼音分组，头像圆 + 姓名 + 号码（仿网页电话）。 */
    private void renderContacts() {
        if (contactsContainer == null) return;
        contactsContainer.removeAllViews();
        if (contacts == null || contacts.isEmpty()) {
            showContactsState("暂无联系人", "点右下角 + 添加。");
            return;
        }
        String group = "";
        for (JSONObject contact : contacts) {
            String name = contact.optString("name", "");
            String key = ContactUtil.groupKey(name);
            if (!key.equals(group)) {
                group = key;
                contactsContainer.addView(Ui.sectionTitle(this, group), Ui.top(this, 14));
            }
            contactsContainer.addView(contactRow(contact), Ui.top(this, 6));
        }
    }

    private View contactRow(JSONObject contact) {
        String name = contact.optString("name", "");
        List<String> numbers = ContactUtil.numbers(contact);
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout row = Ui.row(this);
        TextView avatar = Ui.label(this, name.isEmpty() ? "#" : name.substring(0, 1), 17,
                Color.WHITE, Gravity.CENTER);
        avatar.setTypeface(Typeface.DEFAULT_BOLD);
        avatar.setBackground(Ui.rounded(ContactUtil.avColor(name), 20, 0, 0, this));
        int avatarSize = Ui.dp(this, 40);
        avatar.setLayoutParams(new LinearLayout.LayoutParams(avatarSize, avatarSize));
        row.addView(avatar);
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = Ui.dp(this, 12);
        // 姓名行：名字 + 来源标签（网关 / 本地），来源是每条联系人自己的。
        LinearLayout nameRow = Ui.row(this);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView nameView = Ui.label(this, name.isEmpty() ? "未知" : name, 17, Ui.TEXT, Gravity.START);
        nameRow.addView(nameView, Ui.weight());
        boolean fromGateway = "gateway".equals(contact.optString("source", ""));
        TextView tag = Ui.label(this, fromGateway ? "网关" : "本地", 11,
                fromGateway ? Ui.ACCENT : Ui.MUTED, Gravity.CENTER);
        tag.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        tag.setBackground(Ui.rounded(0, 10,
                fromGateway ? Ui.ACCENT : Ui.BORDER, 1, this));
        nameRow.addView(tag);
        text.addView(nameRow);
        for (String number : numbers) {
            text.addView(Ui.label(this, number, 13, Ui.MUTED, Gravity.START), Ui.top(this, 2));
        }
        row.addView(text, textParams);
        TextView del = Ui.label(this, "✕", 16, Ui.MUTED, Gravity.CENTER);
        del.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        del.setClickable(true);
        del.setFocusable(true);
        del.setOnClickListener(ignored -> deleteContact(contact));
        row.addView(del);
        card.addView(row);
        card.setOnClickListener(ignored -> dialContact(contact));
        return card;
    }

    /** 点联系人拨号：一个号码直接拨，多个号码先选一个（和网页电话一样）。 */
    private void dialContact(JSONObject contact) {
        List<String> numbers = ContactUtil.numbers(contact);
        if (numbers.isEmpty()) return;
        if (numbers.size() == 1) {
            dialContactNumber(numbers.get(0));
            return;
        }
        java.util.List<Ui.SheetItem> items = new java.util.ArrayList<>();
        for (String number : numbers) {
            items.add(new Ui.SheetItem("拨打 " + number, false,
                    () -> dialContactNumber(number)));
        }
        Ui.sheetDialog(this, contact.optString("name", ""), items);
    }

    private void dialContactNumber(String number) {
        showPage(Page.CALLS);
        if (dialNumber != null) dialNumber.setText(number);
        startDial();
    }

    /** 删联系人（和网页电话一样）：一个号码直接确认删，多个号码先选删哪个，
     *  或删整个联系人。网关通讯录走网关，本机通讯录走本地。 */
    private void deleteContact(JSONObject contact) {
        String name = contact.optString("name", "");
        List<String> numbers = ContactUtil.numbers(contact);
        RemoteHost host = hosts.active();
        boolean fromGateway = "gateway".equals(contact.optString("source", ""));
        if (numbers.size() <= 1) {
            String number = numbers.isEmpty() ? "" : numbers.get(0);
            Ui.confirmDialog(this, "删除联系人？", "将删除联系人「" + name + "」。",
                    "删除", () -> deleteContactFromStore(host, name, number, fromGateway));
            return;
        }
        java.util.List<Ui.SheetItem> items = new java.util.ArrayList<>();
        for (String number : numbers) {
            items.add(new Ui.SheetItem("删除号码 " + number, false,
                    () -> deleteContactFromStore(host, name, number, fromGateway)));
        }
        items.add(new Ui.SheetItem("删除整个联系人", true, () ->
                Ui.confirmDialog(this, "删除联系人？",
                        "将删除联系人「" + name + "」的全部号码。",
                        "删除", () -> deleteContactFromStore(host, name, "", fromGateway))));
        Ui.sheetDialog(this, name, items);
    }

    /** Deletes from the contact's own store (gateway vs local, from its
     *  tag) — not from the global sync flag, so deleting a 本地 contact
     *  while sync is on never touches the gateway. */
    private void deleteContactFromStore(RemoteHost host, String name, String number,
            boolean fromGateway) {
        new Thread(() -> {
            if (fromGateway && host == null) {
                runOnUiThread(() -> toast("删除失败，请重试"));
                return;
            }
            if (fromGateway) {
                try {
                    WebApi.deleteContact(host, name, number);
                } catch (Exception failure) {
                    runOnUiThread(() -> toast("删除失败，请重试"));
                    return;
                }
            } else {
                contactStore.delete(name, number);
            }
            runOnUiThread(() -> {
                toast("已删除");
                loadContacts();
            });
        }, "airsim-contact-delete").start();
    }

    private void saveContact() {
        if (contactName == null || contactNumber == null) return;
        String name = contactName.getText().toString().trim();
        String number = contactNumber.getText().toString().trim();
        if (name.isEmpty()) {
            toast("姓名不能为空");
            return;
        }
        if (number.isEmpty()) {
            toast("号码不能为空");
            return;
        }
        RemoteHost host = hosts.active();
        new Thread(() -> {
            if (useGatewayContacts(host)) {
                try {
                    WebApi.addContact(host, name, number);
                } catch (Exception failure) {
                    runOnUiThread(() -> toast("保存失败，请重试"));
                    return;
                }
            } else {
                contactStore.add(name, number);
            }
            runOnUiThread(() -> {
                toast("已保存到通讯录");
                if (contactForm != null) contactForm.setVisibility(View.GONE);
                loadContacts();
            });
        }, "airsim-contact-save").start();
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
            // 长按弹出 MIUI 样式删除确认框：删掉与这个号码的全部短信（仅本机记录）。
            card.setOnLongClickListener(ignored -> {
                Ui.confirmDialog(this, "删除这个会话？",
                        "将删除与 " + thread.peer + " 的全部短信记录（仅本机）。",
                        "删除", () -> {
                            messages.deleteThread(thread.peer);
                            refreshMessages();
                            toast("已删除 " + thread.peer);
                        });
                return true;
            });
            threadsContainer.addView(card, Ui.top(this, 8));
        }
    }

    /** 原地编辑设备名：点铅笔后名字行变成输入框 + 保存/取消，
     *  回车也保存。只能改备注名（留空恢复网关上报名），地址/端口/密钥不动。 */
    private void startInlineEdit(RemoteHost host, LinearLayout top) {
        top.removeAllViews();
        EditText nameField = Ui.input(this, "备注名（留空用设备名）",
                android.text.InputType.TYPE_CLASS_TEXT);
        nameField.setText(host.customName == null ? "" : host.customName);
        nameField.setSelection(nameField.getText().length());
        nameField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        top.addView(nameField, Ui.weight());
        Runnable save = () -> {
            hosts.updateHost(host.agentId, nameField.getText().toString(),
                    null, 0, 0);
            hideKeyboard(nameField);
            refreshDevices();
            refreshHeader();
            refreshCalls();
            toast("已保存");
        };
        TextView saveButton = Ui.secondaryButton(this, "保存");
        saveButton.setTextColor(Ui.ACCENT);
        saveButton.setOnClickListener(ignored -> save.run());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saveParams.leftMargin = Ui.dp(this, 8);
        top.addView(saveButton, saveParams);
        TextView cancelButton = Ui.secondaryButton(this, "取消");
        cancelButton.setOnClickListener(ignored -> {
            hideKeyboard(nameField);
            refreshDevices();
        });
        LinearLayout.LayoutParams cancelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cancelParams.leftMargin = Ui.dp(this, 8);
        top.addView(cancelButton, cancelParams);
        nameField.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                save.run();
                return true;
            }
            return false;
        });
        nameField.requestFocus();
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(nameField,
                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard(View view) {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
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
            top.addView(name);
            // 编辑入口：设备名右侧的铅笔图标，点开编辑弹窗。
            android.widget.ImageView editIcon = new android.widget.ImageView(this);
            int editIconId = getResources().getIdentifier("ic_edit", "drawable",
                    getPackageName());
            if (editIconId != 0) editIcon.setImageResource(editIconId);
            editIcon.setColorFilter(Ui.MUTED);
            editIcon.setContentDescription("编辑设备");
            editIcon.setPadding(Ui.dp(this, 6), Ui.dp(this, 4),
                    Ui.dp(this, 6), Ui.dp(this, 4));
            editIcon.setOnClickListener(ignored -> startInlineEdit(host, top));
            LinearLayout.LayoutParams editIconParams = new LinearLayout.LayoutParams(
                    Ui.dp(this, 32), Ui.dp(this, 28));
            editIconParams.leftMargin = Ui.dp(this, 2);
            top.addView(editIcon, editIconParams);
            top.addView(new View(this), Ui.weight());
            boolean active = host.agentId.equals(activeId);
            TextView badge = Ui.label(this, active ? "当前" : "待机", 11,
                    active ? Ui.ACCENT : Ui.MUTED, Gravity.END);
            top.addView(badge);
            card.addView(top);
            card.addView(Ui.label(this, host.modelLine().isEmpty()
                    ? host.addressLine() : host.modelLine() + "\n" + host.addressLine(),
                    12, Ui.MUTED, Gravity.START), Ui.top(this, 4));
            card.addView(Ui.label(this, "本机号码 " + host.phoneLine(),
                    13, Ui.TEXT, Gravity.START), Ui.top(this, 4));
            String battery = host.batteryPercentText();
            if (battery != null) {
                LinearLayout batteryRow = Ui.row(this);
                Ui.BatteryView batteryIcon = new Ui.BatteryView(this);
                batteryIcon.setLevel(host.batteryPercent, host.batteryCharging);
                batteryRow.addView(batteryIcon, new LinearLayout.LayoutParams(
                        Ui.dp(this, 25), Ui.dp(this, 12)));
                TextView batteryText = Ui.label(this, battery, 13, Ui.MUTED, Gravity.START);
                LinearLayout.LayoutParams batteryTextParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                batteryTextParams.leftMargin = Ui.dp(this, 6);
                batteryRow.addView(batteryText, batteryTextParams);
                card.addView(batteryRow, Ui.top(this, 4));
            }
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

    /** 网页电话同步卡片：开/关切换 + 立即同步。卡片建在 settingsPage()
     *  里（不在 settingsPermissions 里），所以开/关按钮的状态由
     *  refreshSyncToggle() 单独刷新，refreshSettings() 重建时碰不到它。 */
    private LinearLayout buildSyncCard() {
        LinearLayout syncCard = Ui.card(this);
        syncCard.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        syncCard.addView(Ui.overline(this, "网页电话同步"));
        syncCard.addView(Ui.label(this, "联系人和通话记录", 14, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        syncCard.addView(Ui.description(this,
                "与网页电话双向同步：联系人和通话记录两边保持一致。需要使用 Lino 通话网关插件；"
                + "如果检测到网关不是 Lino 通话网关，会自动关闭同步，APP 功能正常使用。"),
                Ui.top(this, 4));
        LinearLayout syncRow = Ui.row(this);
        syncOnBtn = Ui.secondaryButton(this, "开");
        syncOnBtn.setOnClickListener(ignored -> setWebSync(true));
        syncRow.addView(syncOnBtn, Ui.weightEnd(this));
        syncOffBtn = Ui.secondaryButton(this, "关");
        syncOffBtn.setOnClickListener(ignored -> setWebSync(false));
        syncRow.addView(syncOffBtn, Ui.weightStart(this));
        syncCard.addView(syncRow, Ui.top(this, 10));
        LinearLayout syncNowRow = Ui.row(this);
        TextView syncNowBtn = Ui.primaryButton(this, "立即同步", Ui.ACCENT);
        syncNowBtn.setOnClickListener(ignored -> syncNow());
        syncNowRow.addView(syncNowBtn, Ui.weight());
        syncCard.addView(syncNowRow, Ui.top(this, 8));
        refreshSyncToggle();
        return syncCard;
    }

    /** 按当前同步开关刷新开/关按钮的高亮（卡片建成后或开关变化时调用）。 */
    private void refreshSyncToggle() {
        if (syncOnBtn == null || syncOffBtn == null) return;
        boolean syncOn = Ui.webSyncEnabled(this);
        syncOnBtn.setTextColor(syncOn ? Ui.ACCENT : Ui.TEXT);
        syncOffBtn.setTextColor(!syncOn ? Ui.ACCENT : Ui.TEXT);
    }

    /** v31: 拨号页的 SIM 选择器。设备上报多于一个 SIM 卡槽时才显示，
     *  否则隐藏（单卡设备不发送 sim_account）。按钮文案用网关上报的
     *  label（SIM 1 / SIM 2），选中项用主题色高亮。 */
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

        // 手机通讯录导入：把本机通讯录的联系人一次性导入本地通讯录。
        // （原先在 settingsPage() 里，现挪到这里，位于外观/连接模式之后。）
        LinearLayout phoneBook = Ui.card(this);
        phoneBook.addView(Ui.overline(this, "手机通讯录"));
        phoneBook.addView(Ui.description(this, "把本机通讯录里的联系人导入到 App 的本地通讯录；"
                + "已有号码会跳过，不会重复导入；导入的联系人只存本机，不会自动同步到网关。"),
                Ui.top(this, 5));
        importButton = Ui.primaryButton(this,
                importing ? "正在导入…" : "导入手机通讯录联系人", Ui.BLUE);
        importButton.setEnabled(!importing);
        importButton.setOnClickListener(ignored -> onImportContacts());
        phoneBook.addView(importButton, Ui.top(this, 12));
        settingsPermissions.addView(phoneBook, Ui.top(this, 16));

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

        settingsPermissions.addView(buildSystemDialerCard(), Ui.top(this, 16));
    }

    /** 系统拨号接入卡片（v40 root 启用 managed 账户）：开关 + 状态 +
     *  root 启用/还原。ColorOS 没有「通话账户」设置界面，managed 账户
     *  靠 root 改 Telecom 注册表 enabled 启用；启用后系统拨号盘可选
     *  AirSIM 账户、来电弹系统来电界面。无 root 时回退 APP 内拨号。 */
    private LinearLayout buildSystemDialerCard() {
        boolean on = SystemDialer.enabled(this);
        boolean registered = SystemDialer.accountRegistered(this);
        boolean accountEnabled = SystemDialer.accountEnabled(this);
        LinearLayout card = Ui.card(this);
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        card.addView(Ui.overline(this, "系统拨号"));
        card.addView(Ui.label(this, "接入系统拨号", 14, Ui.TEXT, Gravity.START),
                Ui.top(this, 5));
        card.addView(Ui.description(this,
                "开启后 AirSIM 作为通话账户接入系统拨号：APP 内拨号走系统"
                + "通话界面，网关来电弹系统来电界面；系统拨号盘是否显示"
                + " AirSIM 选卡视系统而定，本应用不再拦截系统拨号盘拨号。"
                + "ColorOS 没有通话账户设置界面，账户启用需要 root（优先用"
                + "系统命令启用，不行再修改系统注册表，会先备份，可还原；"
                + "修改后会重启 telecom 服务，SIM 通话服务可能短暂中断，"
                + "请勿在通话中操作；如未生效重启手机即可）。"
                + "无 root 时自动回退 APP 内拨号和来电界面。"
                + "请同时允许本应用自启动、后台运行并关闭电池优化。"
                + "关闭开关恢复 APP 内拨号和来电界面。"),
                Ui.top(this, 4));
        String status;
        int statusColor;
        if (!on) {
            status = "状态：未开启";
            statusColor = Ui.WARNING;
        } else if (accountEnabled) {
            status = "状态：已开启，AirSIM 账户已启用，"
                    + "APP 拨号走系统通话界面";
            statusColor = Ui.SUCCESS;
        } else if (registered) {
            status = "状态：已开启，账户已注册但未启用，"
                    + "点下方按钮用 root 启用（当前回退 APP 内拨号）";
            statusColor = Ui.WARNING;
        } else {
            status = "状态：已开启，但账户注册失败"
                    + "（当前回退 APP 内拨号）";
            statusColor = Ui.WARNING;
        }
        card.addView(Ui.label(this, status, 12, statusColor, Gravity.START),
                Ui.top(this, 6));
        LinearLayout row = Ui.row(this);
        TextView onBtn = Ui.secondaryButton(this, "开");
        onBtn.setTextColor(on ? Ui.ACCENT : Ui.TEXT);
        onBtn.setOnClickListener(ignored -> setSystemDialer(true));
        row.addView(onBtn, Ui.weightEnd(this));
        TextView offBtn = Ui.secondaryButton(this, "关");
        offBtn.setTextColor(!on ? Ui.ACCENT : Ui.TEXT);
        offBtn.setOnClickListener(ignored -> setSystemDialer(false));
        row.addView(offBtn, Ui.weightStart(this));
        card.addView(row, Ui.top(this, 10));
        if (on && !accountEnabled) {
            TextView root = Ui.primaryButton(this, "用 root 启用账户", Ui.ACCENT);
            root.setOnClickListener(ignored -> runRootEnable());
            card.addView(root, Ui.top(this, 8));
        }
        if (RootAccountEnabler.hasBackup(this)) {
            TextView restore = Ui.secondaryButton(this, "还原 root 修改前备份");
            restore.setOnClickListener(ignored -> runRootRestore());
            card.addView(restore, Ui.top(this, 8));
        }
        // v47 root 增强（可选，默认关）：一键授予全部权限/appops
        // 并解除后台限制，可还原；不设默认拨号、不装系统应用。
        boolean enhanced = RootEnhancer.applied(this);
        card.addView(Ui.description(this, "root 增强（可选）：一键授予"
                + "麦克风/通知/全屏通知等权限与 appops，加入 Doze 白名单"
                + "并解除后台限制，免手动授权；可一键还原。"
                + (enhanced ? "当前：已应用。" : "当前：未应用。")),
                Ui.top(this, 10));
        TextView enhance = Ui.secondaryButton(this,
                enhanced ? "还原 root 增强" : "应用 root 增强");
        enhance.setOnClickListener(ignored -> runRootEnhance(!enhanced));
        card.addView(enhance, Ui.top(this, 8));
        // v43: 诊断整段不再显示在设置页，只留上面状态一行；
        // 诊断内容全部进调试日志（连点「关于」5 次导出）。
        DebugLog.log(this, "system-dialer", "card state on=" + on
                + " registered=" + registered
                + " accountEnabled=" + accountEnabled
                + " rootBackup=" + RootAccountEnabler.hasBackup(this)
                + " fullScreen=" + CallNotifier.canUseFullScreenIntent(this));
        return card;
    }

    /** root 启用 managed 账户：su 弹窗授权后改注册表并重载 telecom。 */
    private void runRootEnable() {
        toast("正在用 root 启用账户，请在弹窗中允许");
        RootAccountEnabler.enableAsync(this, (ok, message) -> {
            toast(message);
            if (dialButton != null) dialButton.setText(dialButtonLabel());
            refreshSettings();
        });
    }

    private void runRootEnhance(boolean apply) {
        toast(apply ? "正在应用 root 增强，请在弹窗中允许"
                : "正在还原 root 增强，请在弹窗中允许");
        RootEnhancer.Callback done = (ok, message) -> {
            toast(message);
            refreshSettings();
        };
        if (apply) RootEnhancer.applyAsync(this, done);
        else RootEnhancer.restoreAsync(this, done);
    }

    private void runRootRestore() {
        toast("正在用 root 还原账户状态，请在弹窗中允许");
        RootAccountEnabler.restoreAsync(this, (ok, message) -> {
            toast(message);
            if (dialButton != null) dialButton.setText(dialButtonLabel());
            refreshSettings();
        });
    }

    private String dialButtonLabel() {
        return SystemDialer.enabled(this) && SystemDialer.accountEnabled(this)
                ? "通过系统拨号（AirSIM）" : "通过已配对设备拨号";
    }

    private void setSystemDialer(boolean value) {
        if (value) {
            java.util.List<String> permissions = new java.util.ArrayList<>();
            if (!hasPermission(Manifest.permission.MANAGE_OWN_CALLS)) {
                permissions.add(Manifest.permission.MANAGE_OWN_CALLS);
            }
            if (!hasPermission(Manifest.permission.CALL_PHONE)) {
                permissions.add(Manifest.permission.CALL_PHONE);
            }
            if (!hasPermission(Manifest.permission.READ_PHONE_NUMBERS)) {
                permissions.add(Manifest.permission.READ_PHONE_NUMBERS);
            }
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                permissions.add(Manifest.permission.RECORD_AUDIO);
            }
            if (android.os.Build.VERSION.SDK_INT >= 31
                    && !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (!permissions.isEmpty()) {
                requestPermissions(permissions.toArray(new String[0]), REQUEST_AUDIO);
            }
        }
        boolean ok = SystemDialer.setEnabled(this, value);
        if (value && !ok) {
            toast("系统拒绝注册通话账户，无法接入系统拨号");
            refreshSettings();
        } else if (value && SystemDialer.accountEnabled(this)) {
            toast("已开启，APP 拨号走系统通话界面");
            refreshSettings();
        } else if (value) {
            // Managed account registered but disabled (ColorOS has
            // no calling-account settings): enable it via root.
            refreshSettings();
            runRootEnable();
        } else {
            toast("已关闭系统拨号接入");
            refreshSettings();
        }
        if (dialButton != null) dialButton.setText(dialButtonLabel());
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
        if (SystemDialer.enabled(this) && SystemDialer.accountEnabled(this)) {
            // System-dialer mode (li's specified behaviour): in-app
            // dialing is disabled -- place the call through Telecom
            // with the managed AirSIM account and let the system
            // in-call UI own it; no app call screen is opened.
            // Turning the toggle off restores in-app dialing below.
            SystemDialer.recordDiag(this, "appdial", "");
            boolean placed = SystemDialer.placeOutgoing(this, number, true);
            if (placed) {
                toast("已通过系统拨号");
                return;
            }
            toast("系统拨号失败，已回退 APP 内拨号");
        } else if (SystemDialer.enabled(this)) {
            // Toggle on but account not root-enabled yet: never lose
            // the call, fall back to in-app dialing below.
            toast("AirSIM 账户未启用，已回退 APP 内拨号");
        }
        dialButton.setEnabled(false);
        dialButton.setText("正在拨号…");
        String operationId = UUID.randomUUID().toString().toLowerCase();
        boolean relay = shouldUseRelay(host);
        String simAccount = SimSlots.selectedSim(this, host.agentId);
        new Thread(() -> {
            String error = "";
            RelayApi.RelayCall relayCall = null;
            try {
                if (relay) {
                    relayCall = new RelayApi(host).dial(host.agentId, number, simAccount);
                } else {
                    new AirSIMApi(host).dial(number, operationId, simAccount);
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
                    dialButton.setText(dialButtonLabel());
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
                dialButton.setText(dialButtonLabel());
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

    /** 网页电话同步开关：开启时检测一次网关，告诉用户同步能不能用。 */
    private void setWebSync(boolean enabled) {
        Ui.setWebSyncEnabled(this, enabled);
        refreshSyncToggle();
        refreshSettings();
        if (!enabled) {
            gatewayCallRecords = null;
            toast("已关闭网页电话同步");
            return;
        }
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            return;
        }
        new Thread(() -> {
            WebApi.Gateway gate = checkGatewayAndAutoOffSync(host);
            runOnUiThread(() -> {
                if (gate == WebApi.Gateway.OURS) {
                    toast("已开启网页电话同步");
                    if (page == Page.CALLS) fetchGatewayCalls();
                } else if (gate == WebApi.Gateway.UNREACHABLE && isRelay()) {
                    Ui.infoDialog(this, "同步暂不可用",
                            "当前通过 Relay 连接，无法访问网关，同步暂不可用。回到局域网后自动恢复。");
                } else if (gate == WebApi.Gateway.NOT_OURS) {
                    showSyncOffDialog("同步已关闭",
                            "当前网关不是 Lino 通话网关，已自动关闭网页电话同步；APP 功能正常使用，本地联系人和通话记录不受影响。");
                } else {
                    showSyncOffDialog("同步功能无法使用",
                            "当前网关不是 Lino 通话网关，APP 功能正常使用，同步功能无法使用。");
                }
            });
        }, "airsim-sync-check").start();
    }

    /** 立即同步：马上从网关拉最新的联系人和通话记录，不用等下次打开页面。 */
    private void syncNow() {
        if (!Ui.webSyncEnabled(this)) {
            toast("同步已关闭，请先开启");
            return;
        }
        RemoteHost host = hosts.active();
        if (host == null) {
            toast("请先配对设备");
            return;
        }
        new Thread(() -> {
            WebApi.Gateway gate = checkGatewayAndAutoOffSync(host);
            if (gate != WebApi.Gateway.OURS) {
                runOnUiThread(() -> {
                    if (gate == WebApi.Gateway.UNREACHABLE && isRelay()) {
                        Ui.infoDialog(this, "同步暂不可用",
                                "当前通过 Relay 连接，无法访问网关，同步暂不可用。回到局域网后自动恢复。");
                    } else if (gate == WebApi.Gateway.NOT_OURS) {
                        showSyncOffDialog("同步已关闭",
                                "当前网关不是 Lino 通话网关，已自动关闭网页电话同步；APP 功能正常使用，本地联系人和通话记录不受影响。");
                    } else {
                        showSyncOffDialog("同步功能无法使用",
                                "当前网关不是 Lino 通话网关，APP 功能正常使用，同步功能无法使用。");
                    }
                });
                return;
            }
            List<JSONObject> fetchedContacts;
            List<JSONObject> fetchedCalls;
            try {
                fetchedContacts = WebApi.contacts(host);
                fetchedCalls = WebApi.gatewayCalls(host);
            } catch (Exception failure) {
                runOnUiThread(() -> toast("同步失败，请重试"));
                return;
            }
            // 立即同步时把本机联系人也上传到网关：网关已有的号码跳过，
            // 单个失败不中断其余；本机联系人上传后仍保留在本地。
            int uploaded = 0;
            int skipped = 0;
            int failed = 0;
            java.util.Set<String> gatewayNumbers = new java.util.HashSet<>();
            for (JSONObject contact : fetchedContacts) {
                for (String number : ContactUtil.numbers(contact)) gatewayNumbers.add(number);
            }
            for (JSONObject contact : contactStore.list()) {
                String name = contact.optString("name", "");
                for (String number : ContactUtil.numbers(contact)) {
                    if (gatewayNumbers.contains(number)) {
                        skipped++;
                        continue;
                    }
                    try {
                        WebApi.addContact(host, name, number);
                        gatewayNumbers.add(number);
                        uploaded++;
                    } catch (Exception failure) {
                        failed++;
                    }
                }
            }
            // 上传后重拉一次网关通讯录（带上刚上传的），再按合并规则显示。
            List<JSONObject> merged;
            try {
                merged = ContactUtil.sort(
                        mergeContacts(WebApi.contacts(host), contactStore.list()));
            } catch (Exception failure) {
                merged = ContactUtil.sort(mergeContacts(fetchedContacts, contactStore.list()));
            }
            final List<JSONObject> shownContacts = merged;
            final int up = uploaded;
            final int skip = skipped;
            final int fail = failed;
            runOnUiThread(() -> {
                contacts = shownContacts;
                gatewayCallRecords = fetchedCalls;
                lastRecentSignature = Integer.MIN_VALUE;
                refreshCalls();
                if (contactsContainer != null) renderContacts();
                int considered = up + skip + fail;
                if (considered == 0) {
                    toast("同步完成");
                } else {
                    toast("同步完成：上传 " + up + " 个本地联系人，跳过 " + skip + " 个重复"
                            + (fail > 0 ? "，" + fail + " 个失败" : ""));
                }
            });
        }, "airsim-sync-now").start();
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

    /** 导入手机通讯录：权限只在点按钮时才要，启动时不问。 */
    private void onImportContacts() {
        if (importing) return;
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS},
                    REQUEST_IMPORT_CONTACTS);
            return;
        }
        runContactImport();
    }

    private void runContactImport() {
        if (importing) return;
        importing = true;
        if (importButton != null) {
            importButton.setEnabled(false);
            importButton.setText("正在导入…");
        }
        new Thread(() -> {
            ContactImporter.Result result =
                    ContactImporter.importFromSystem(this, contactStore);
            runOnUiThread(() -> {
                importing = false;
                if (importButton != null) {
                    importButton.setEnabled(true);
                    importButton.setText("导入手机通讯录联系人");
                }
                if (result.total == 0) {
                    toast("手机通讯录里没有带号码的联系人");
                } else {
                    toast("已导入 " + result.imported + " 个联系人，跳过 "
                            + result.skipped + " 个（重复/无号码）");
                }
            });
        }).start();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_IMPORT_CONTACTS) return;
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            runContactImport();
            return;
        }
        if (shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)) {
            toast("需要通讯录权限才能导入");
        } else {
            toast("请在系统设置里给 AirSIM 开通讯录权限");
        }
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
            return "0.1.18";
        }
    }


    /** 连点「关于」5 次导出调试日志（v43）：2 秒内连续计数，
     *  间隔超时重新计数；第 5 次打开系统保存对话框（SAF）。 */
    private void onAboutTapped() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - aboutLastTapAt > 2_000) aboutTapCount = 0;
        aboutLastTapAt = now;
        aboutTapCount++;
        if (aboutTapCount < 5) return;
        aboutTapCount = 0;
        DebugLog.log(this, "debug", "log export requested via about x5");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, DebugLog.exportFileName());
        try {
            startActivityForResult(intent, REQUEST_EXPORT_LOG);
        } catch (RuntimeException error) {
            DebugLog.log(this, "debug", "export picker failed", error);
            toast("无法打开保存对话框");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode,
            Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_EXPORT_LOG) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            toast("已取消导出日志");
            return;
        }
        Uri target = data.getData();
        new Thread(() -> {
            try (java.io.OutputStream out =
                    getContentResolver().openOutputStream(target)) {
                if (out == null) throw new java.io.IOException("no stream");
                long bytes = DebugLog.exportTo(this, out);
                DebugLog.log(this, "debug", "log exported bytes=" + bytes);
                runOnUiThread(() -> toast("调试日志已导出（" + bytes + " 字节）"));
            } catch (Exception error) {
                DebugLog.log(this, "debug", "log export failed", error);
                runOnUiThread(() -> toast("导出日志失败：" + error.getMessage()));
            }
        }, "airsim-export-log").start();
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
