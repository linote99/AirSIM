package com.airsim.remote;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.PhoneNumberUtils;

import java.util.Collections;

/**
 * Optional system-dialer integration, managed-account mode (v40).
 *
 * History: v37 used a managed (CAPABILITY_CALL_PROVIDER) account,
 * which needs the user to enable it under system calling-account
 * settings -- ColorOS removes that screen entirely. v38/v39 fell
 * back to a self-managed account plus call-redirection / outgoing
 * broadcast interception; ColorOS grants the role but never
 * delivers either channel, and self-managed placeCall gets no
 * system in-call UI there. The phone has root, so v40 returns to
 * the managed account and enables it by flipping the enabled flag
 * in Telecom's registrar state file (RootAccountEnabler). Once
 * enabled, AirSIM appears in the system dialer's account picker
 * like a SIM, outgoing calls get the system in-call UI, and
 * gateway incoming calls raise the system incoming UI.
 *
 * v42 removed the system-dialer outgoing interception
 * (call-redirection service, outgoing-call broadcast and the
 * SIM/AirSIM choice popup) at the user's request: the only
 * system-dialer path left is dialing from inside the app through
 * Telecom (placeCall with the managed account) plus system
 * incoming UI for gateway calls. Without root the account stays
 * disabled and the app falls back to in-app dialing/incoming UI.
 *
 * The gateway protocol is unchanged; this is purely a client-side
 * Telecom bridge. Default off: when off the app keeps its own
 * dialer and incoming-call UI exactly as before (v36 behaviour).
 */
public final class SystemDialer {
    private static final String PREFS = "airsim_system_dialer";
    private static final String KEY_ENABLED = "enabled";
    /** Fresh id for v40: re-registering an old handle with different
     *  capabilities (v37 managed / v38-v39 self-managed) can be
     *  rejected, so use a new handle and unregister both old ones. */
    private static final String ACCOUNT_ID = "airsim_gateway_managed";
    private static final String[] LEGACY_ACCOUNT_IDS = {
            "airsim_gateway", "airsim_gateway_self"};

    public static String accountId() {
        return ACCOUNT_ID;
    }

    public static final String EXTRA_HOST_ID = "airsim_host_id";
    public static final String EXTRA_CALL_ID = "airsim_call_id";
    public static final String EXTRA_NUMBER = "airsim_number";
    public static final String EXTRA_RELAY_UUID = "airsim_relay_uuid";
    public static final String EXTRA_RELAY_GENERATION = "airsim_relay_generation";
    public static final String EXTRA_RELAY_SECRET = "airsim_relay_secret";
    public static final String EXTRA_RELAY_MEDIA_URL = "airsim_relay_media_url";
    public static final String EXTRA_RELAY_AGENT_ID = "airsim_relay_agent_id";
    /** In outgoing-call extras: caller already showed the call UI. */
    public static final String EXTRA_UI_SHOWN = "airsim_ui_shown";

    /** Call id last handed to Telecom, so the long-poll does not report
     *  the same ringing call on every snapshot. */
    private static volatile String reportedCallId = "";
    /** v46: LAN and Relay report the same ringing call under
     *  different ids; dedup must also key on number + time window,
     *  or Telecom gets two Connections and rejecting the spare
     *  one rejects the real call at the gateway. */
    private static volatile String reportedNumber = "";
    private static volatile long reportedAt = 0;

    private SystemDialer() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** User toggle in app settings. Default off. */
    public static boolean enabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static PhoneAccountHandle handle(Context context) {
        return new PhoneAccountHandle(
                new ComponentName(context.getApplicationContext(),
                        AirSIMConnectionService.class),
                ACCOUNT_ID);
    }

    private static PhoneAccountHandle legacyHandle(Context context,
                                                  String id) {
        return new PhoneAccountHandle(
                new ComponentName(context.getApplicationContext(),
                        AirSIMConnectionService.class),
                id);
    }

    private static void unregisterLegacy(Context context,
                                         TelecomManager telecom) {
        for (String id : LEGACY_ACCOUNT_IDS) {
            unregisterQuietly(telecom, legacyHandle(context, id));
        }
    }

    /**
     * Flip the toggle. Turning on registers (or refreshes) the
     * managed account; it still needs enablement (root, see
     * RootAccountEnabler) before Telecom will use it. Turning off
     * unregisters it. Returns false when registration was rejected
     * by the OS.
     */
    public static boolean setEnabled(Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply();
        if (value) return registerAccount(context);
        reportedCallId = "";
        reportedNumber = "";
        reportedAt = 0;
        TelecomManager telecom = telecom(context);
        if (telecom != null) {
            unregisterQuietly(telecom, handle(context));
            unregisterLegacy(context, telecom);
        }
        return true;
    }

    /**
     * Register/refresh the account label and address from the active
     * host. v41: the full outcome (exception class+message, or
     * no-exception plus post-register verification) is recorded in
     * the "register" diagnostic -- on ColorOS v40 reported
     * "注册失败/未注册" with no exception captured, so it was
     * impossible to tell a rejected registration from a registered
     * but disabled account that getPhoneAccount filters out.
     * Returns true only when registration is verified (own
     * registered-account list contains the handle, or
     * getPhoneAccount returns it); a no-exception registration that
     * cannot be verified returns false with the detail recorded.
     */
    public static boolean registerAccount(Context context) {
        TelecomManager telecom = telecom(context);
        if (telecom == null) {
            recordDiag(context, "register", "无 TelecomManager 服务");
            return false;
        }
        unregisterLegacy(context, telecom);
        RemoteHost host = new HostStore(context).active();
        String label = host == null ? "AirSIM"
                : "AirSIM · " + host.displayName();
        String number = host == null || host.phoneNumber == null
                ? "" : host.phoneNumber.trim();
        PhoneAccount account = buildAccount(context, label, number, true);
        try {
            PhoneAccount existing = telecom.getPhoneAccount(handle(context));
            if (existing != null
                    && label.equals(String.valueOf(existing.getLabel()))
                    && java.util.Objects.equals(account.getAddress(),
                            existing.getAddress())) {
                // Nothing to refresh. Re-registering would make
                // Telecom rewrite the registrar file from its
                // in-memory state, clobbering a root enable edit
                // that has not been reloaded yet.
                recordDiag(context, "register",
                        "账户已存在且无需刷新，enabled=" + existing.isEnabled());
                return true;
            }
        } catch (RuntimeException error) {
            // getPhoneAccount itself failing is diagnostic gold;
            // still attempt registration below.
            recordDiag(context, "register", "getPhoneAccount 异常 "
                    + describe(error) + "，继续尝试注册");
        }
        RuntimeException failure = tryRegister(telecom, account);
        if (failure != null) {
            // Retry with a minimal account (no icon/address/
            // description): OEM Telecom builds sometimes reject
            // the extras while accepting the bare account.
            RuntimeException minimalFailure = tryRegister(telecom,
                    buildAccount(context, label, "", false));
            if (minimalFailure == null) {
                recordDiag(context, "register", "完整账户被拒 "
                        + describe(failure) + "；最小账户注册无异常，"
                        + verifyDetail(context));
                return accountRegistered(context);
            }
            recordDiag(context, "register", "注册异常 完整="
                    + describe(failure) + " 最小=" + describe(minimalFailure));
            return false;
        }
        boolean verified = accountRegistered(context);
        recordDiag(context, "register", "注册无异常，" + verifyDetail(context)
                + (verified ? "" : "（未验证到账户，可能被系统过滤或清理）"));
        return verified;
    }

    private static PhoneAccount buildAccount(Context context, String label,
                                             String number, boolean full) {
        PhoneAccount.Builder builder = new PhoneAccount.Builder(handle(context), label)
                .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
                .setSupportedUriSchemes(Collections.singletonList(PhoneAccount.SCHEME_TEL));
        if (full) {
            builder.setShortDescription("通过已配对设备拨打和接听电话");
            if (!number.isEmpty()) {
                builder.setAddress(Uri.fromParts(
                        PhoneAccount.SCHEME_TEL, number, null));
            }
            try {
                int iconId = context.getResources().getIdentifier(
                        "ic_launcher", "mipmap", context.getPackageName());
                if (iconId != 0) {
                    builder.setIcon(Icon.createWithResource(context, iconId));
                }
            } catch (RuntimeException ignored) {
                // Icon is cosmetic; some OEM builds reject app icons here.
            }
        }
        return builder.build();
    }

    private static RuntimeException tryRegister(TelecomManager telecom,
                                                PhoneAccount account) {
        try {
            telecom.registerPhoneAccount(account);
            return null;
        } catch (RuntimeException error) {
            android.util.Log.w("AirSIMRemote", "phone account register failed: "
                    + describe(error));
            return error;
        }
    }

    static String describe(Throwable error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    /** Post-register verification detail: own registered list ids,
     *  getPhoneAccount visibility and enabled flag. */
    private static String verifyDetail(Context context) {
        StringBuilder detail = new StringBuilder("验证：");
        java.util.List<PhoneAccount> registered = registeredAccounts(context);
        if (registered == null) {
            detail.append("注册列表 API 不可用/异常");
        } else {
            detail.append("注册列表=[");
            for (int i = 0; i < registered.size(); i++) {
                if (i > 0) detail.append(",");
                detail.append(registered.get(i).getAccountHandle().getId());
            }
            detail.append("]");
        }
        TelecomManager telecom = telecom(context);
        try {
            PhoneAccount account = telecom == null ? null
                    : telecom.getPhoneAccount(handle(context));
            detail.append("，getPhoneAccount=")
                    .append(account == null ? "null"
                            : "enabled=" + account.isEnabled());
        } catch (RuntimeException error) {
            detail.append("，getPhoneAccount 异常 ").append(describe(error));
        }
        return detail.toString();
    }

    /** Own registered accounts via getRegisteredPhoneAccounts
     *  (API 34+; includes disabled accounts, unlike the possibly
     *  enabled-only getPhoneAccount on some OEM builds). Null when
     *  unavailable. */
    private static java.util.List<PhoneAccount> registeredAccounts(Context context) {
        if (android.os.Build.VERSION.SDK_INT < 34) return null;
        TelecomManager telecom = telecom(context);
        if (telecom == null) return null;
        try {
            return telecom.getRegisteredPhoneAccounts();
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static void unregisterQuietly(TelecomManager telecom,
                                          PhoneAccountHandle handle) {
        try {
            telecom.unregisterPhoneAccount(handle);
        } catch (RuntimeException ignored) {
            // Not registered (or OEM quirk); nothing to clean up.
        }
    }

    /** True when the managed account is registered with Telecom
     *  (it may still be disabled pending root enablement). Checks
     *  the own-registered list first: some OEM builds return null
     *  from getPhoneAccount for a disabled third-party account,
     *  which made v40 report a registered account as 未注册. */
    public static boolean accountRegistered(Context context) {
        java.util.List<PhoneAccount> registered = registeredAccounts(context);
        if (registered != null) {
            for (PhoneAccount account : registered) {
                if (ACCOUNT_ID.equals(account.getAccountHandle().getId())) {
                    return true;
                }
            }
            // List is authoritative for own accounts on AOSP; still
            // fall through to getPhoneAccount in case the OEM list
            // is filtered differently.
        }
        TelecomManager telecom = telecom(context);
        if (telecom == null) return false;
        try {
            return telecom.getPhoneAccount(handle(context)) != null;
        } catch (RuntimeException error) {
            return false;
        }
    }

    /** True when the managed account is registered AND enabled, i.e.
     *  Telecom will actually place/report calls through it and the
     *  system dialer picker shows it. */
    public static boolean accountEnabled(Context context) {
        TelecomManager telecom = telecom(context);
        if (telecom != null) {
            try {
                PhoneAccount account = telecom.getPhoneAccount(handle(context));
                if (account != null && account.isEnabled()) return true;
                if (account != null) return false;
            } catch (RuntimeException ignored) {
                // Fall through to the registered list.
            }
        }
        java.util.List<PhoneAccount> registered = registeredAccounts(context);
        if (registered != null) {
            for (PhoneAccount account : registered) {
                if (ACCOUNT_ID.equals(account.getAccountHandle().getId())) {
                    return account.isEnabled();
                }
            }
        }
        return false;
    }

    /** Telecom reporting should happen right now. */
    public static boolean active(Context context) {
        return enabled(context) && accountEnabled(context);
    }

    /** Emergency numbers are never intercepted or re-routed. */
    public static boolean isEmergency(String number) {
        if (number == null) return false;
        String digits = number.replaceAll("[^0-9+]", "");
        return PhoneNumberUtils.isEmergencyNumber(digits)
                || "110".equals(digits) || "119".equals(digits)
                || "120".equals(digits) || "122".equals(digits)
                || "112".equals(digits) || "911".equals(digits);
    }

    // -- Diagnostics -------------------------------------------------------
    // Registration / root-enable outcomes are timestamped here and
    // surfaced on the settings card, so what ColorOS actually did
    // is visible on-device instead of guessed.

    /** Record a diagnostic event ("register" / "registrar" /
     *  "cmdtelecom" / "root" / "appdial") with a short detail. */
    public static void recordDiag(Context context, String event, String detail) {
        if (context == null) return;
        prefs(context).edit()
                .putLong("diag_" + event + "_at", System.currentTimeMillis())
                .putString("diag_" + event + "_detail",
                        detail == null ? "" : detail)
                .commit();
        android.util.Log.i("AirSIMRemote", "diag " + event + " " + detail);
        DebugLog.log(context, "system-dialer", event + " " + detail);
    }

    /** Last event time (epoch ms), or 0 when it never happened. */
    public static long diagAt(Context context, String event) {
        return prefs(context).getLong("diag_" + event + "_at", 0);
    }

    public static String diagDetail(Context context, String event) {
        return prefs(context).getString("diag_" + event + "_detail", "");
    }

    // -- Outgoing ----------------------------------------------------------

    /**
     * Place an outgoing call through the managed account. Telecom
     * binds AirSIMConnectionService, which dials via the gateway
     * and mirrors state; the system in-call UI owns the call.
     * Returns false when the account is not enabled yet, so the
     * caller can fall back to in-app dialing instead of losing
     * the call.
     */
    public static boolean placeOutgoing(Context context, String number,
                                        boolean systemUi) {
        if (number == null || number.trim().isEmpty() || isEmergency(number)) {
            DebugLog.log(context, "placeCall", "refused empty/emergency number="
                    + DebugLog.mask(number));
            return false;
        }
        TelecomManager telecom = telecom(context);
        if (telecom == null) {
            DebugLog.log(context, "placeCall", "refused no TelecomManager");
            return false;
        }
        if (!accountEnabled(context)) {
            DebugLog.log(context, "placeCall", "refused account not enabled"
                    + " registered=" + accountRegistered(context)
                    + " number=" + DebugLog.mask(number));
            return false;
        }
        Bundle extras = new Bundle();
        extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE,
                handle(context));
        extras.putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, false);
        Bundle callExtras = new Bundle();
        callExtras.putBoolean(EXTRA_UI_SHOWN, systemUi);
        callExtras.putString(EXTRA_NUMBER, number.trim());
        extras.putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, callExtras);
        try {
            telecom.placeCall(
                    Uri.fromParts(PhoneAccount.SCHEME_TEL, number.trim(), null),
                    extras);
            DebugLog.log(context, "placeCall", "placed number="
                    + DebugLog.mask(number) + " systemUi=" + systemUi);
            return true;
        } catch (RuntimeException error) {
            // SecurityException when CALL_PHONE is missing on some
            // builds; caller falls back to in-app dialing.
            android.util.Log.w("AirSIMRemote", "placeCall failed: "
                    + error.getClass().getSimpleName());
            DebugLog.log(context, "placeCall", "failed number="
                    + DebugLog.mask(number), error);
            return false;
        }
    }

    // -- Incoming ----------------------------------------------------------

    /**
     * Report a ringing gateway call to Telecom; with the managed
     * account enabled the system incoming UI owns the call, so the
     * caller suppresses the app's own incoming page when this
     * returns true (AirSIMConnectionService re-shows it if Telecom
     * refuses the connection). Duplicate snapshots of the same
     * call are reported once. Returns false when the account is
     * not enabled, so the app UI remains the fallback.
     */
    public static synchronized boolean reportIncoming(Context context, RemoteHost host,
                                         RemoteState.ActiveCall call) {
        if (host == null || call == null || !enabled(context)) return false;
        String incomingNumber = call.number == null ? "" : call.number.trim();
        boolean sameCall = call.id.equals(reportedCallId)
                || (!reportedCallId.isEmpty()
                    && System.currentTimeMillis() - reportedAt < 90_000
                    && (incomingNumber.isEmpty() || reportedNumber.isEmpty()
                        || incomingNumber.equals(reportedNumber)));
        if (sameCall) {
            DebugLog.log(context, "incoming",
                    "duplicate report suppressed number="
                    + DebugLog.mask(incomingNumber)
                    + " relay=" + call.relay);
            return true;
        }
        if (!accountEnabled(context)) {
            DebugLog.log(context, "incoming", "not reported account not enabled"
                    + " registered=" + accountRegistered(context)
                    + " number=" + DebugLog.mask(call.number));
            return false;
        }
        TelecomManager telecom = telecom(context);
        if (telecom == null) return false;
        Bundle extras = new Bundle();
        String number = call.number == null ? "" : call.number.trim();
        if (!number.isEmpty()) {
            extras.putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                    Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null));
        }
        extras.putString(EXTRA_HOST_ID, host.agentId);
        extras.putString(EXTRA_CALL_ID, call.id);
        extras.putString(EXTRA_NUMBER, number);
        if (call.relay) {
            extras.putString(EXTRA_RELAY_UUID, call.callUuid);
            extras.putLong(EXTRA_RELAY_GENERATION, call.generation);
            extras.putString(EXTRA_RELAY_SECRET, call.callSecret);
            extras.putString(EXTRA_RELAY_MEDIA_URL, call.mediaUrl);
            extras.putString(EXTRA_RELAY_AGENT_ID, call.agentId);
        }
        try {
            telecom.addNewIncomingCall(handle(context), extras);
            reportedCallId = call.id;
            reportedNumber = number;
            reportedAt = System.currentTimeMillis();
            DebugLog.log(context, "incoming", "reported to Telecom number="
                    + DebugLog.mask(number) + " relay=" + call.relay);
            return true;
        } catch (RuntimeException error) {
            android.util.Log.w("AirSIMRemote", "addNewIncomingCall failed: "
                    + error.getClass().getSimpleName());
            DebugLog.log(context, "incoming", "addNewIncomingCall failed", error);
            return false;
        }
    }

    /** Forget the reported call once it leaves the ringing state. */
    public static synchronized void clearReported(String callId) {
        if (callId == null || callId.isEmpty() || callId.equals(reportedCallId)) {
            reportedCallId = "";
            reportedNumber = "";
            reportedAt = 0;
        }
    }

    private static TelecomManager telecom(Context context) {
        return (TelecomManager) context.getApplicationContext()
                .getSystemService(Context.TELECOM_SERVICE);
    }
}
