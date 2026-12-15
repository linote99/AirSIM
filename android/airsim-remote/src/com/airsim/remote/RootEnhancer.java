package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Optional root enhancement (v47), settings opt-in, default off.
 *
 * One tap runs, via su:
 * 1. Grant every runtime permission the app declares (mic,
 *    notifications, phone numbers, call phone, contacts,
 *    Bluetooth) plus appops allows (RECORD_AUDIO, POST_NOTIFICATION,
 *    USE_FULL_SCREEN_INTENT, START_FOREGROUND, RUN_IN_BACKGROUND,
 *    RUN_ANY_IN_BACKGROUND, WAKE_LOCK) -- no manual granting.
 * 2. Lift background limits: deviceidle (Doze) whitelist,
 *    standby bucket = active, background appops allow.
 *
 * Everything is reversible from the same card: appops reset,
 * deviceidle whitelist removal, standby bucket back to working_set.
 * Granted runtime permissions are left in place on restore (they
 * are the app's normal permissions; revoking them mid-use would
 * break calls) -- the user can revoke in system settings.
 *
 * Deliberately NOT done here:
 * - Default-dialer role (android.app.role.DIALER): the app has no
 *   InCallService / dialer intent filters, so it does not qualify;
 *   forcing the holder via cmd role would replace the system
 *   in-call UI with nothing and break SIM calls. The managed
 *   PhoneAccount already gives system UI without taking over.
 * - Call-redirection role: granted in v38/v39 but ColorOS never
 *   delivered it, and the interception was removed in v42 at the
 *   user's request.
 * - priv-app install: evaluated only, never executed automatically
 *   (see release notes / report).
 */
public final class RootEnhancer {
    private static final String PREFS = "airsim_root_enhance";
    private static final String KEY_APPLIED = "applied";

    private static final String[] PERMISSIONS = {
            "android.permission.RECORD_AUDIO",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.READ_PHONE_NUMBERS",
            "android.permission.CALL_PHONE",
            "android.permission.MANAGE_OWN_CALLS",
            "android.permission.READ_CONTACTS",
            "android.permission.BLUETOOTH_CONNECT",
    };

    private static final String[] APPOPS = {
            "RECORD_AUDIO",
            "POST_NOTIFICATION",
            "USE_FULL_SCREEN_INTENT",
            "START_FOREGROUND",
            "RUN_IN_BACKGROUND",
            "RUN_ANY_IN_BACKGROUND",
            "WAKE_LOCK",
            "AUTO_START",
            "SYSTEM_ALERT_WINDOW",
    };

    // v49: signature-level capture permissions; pm grant will
    // likely refuse, each result is logged individually.
    private static final String[] SIGNATURE_PERMISSIONS = {
            "android.permission.CAPTURE_AUDIO_HOTWORD",
            "android.permission.CAPTURE_AUDIO_OUTPUT",
            "android.permission.CAPTURE_VOICE_COMMUNICATION_OUTPUT",
    };

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private RootEnhancer() {}

    public static boolean applied(Context context) {
        return prefs(context).getBoolean(KEY_APPLIED, false);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void applyAsync(Context context, Callback callback) {
        runAsync(context, true, callback);
    }

    public static void restoreAsync(Context context, Callback callback) {
        runAsync(context, false, callback);
    }

    private static void runAsync(Context context, boolean apply,
                                 Callback callback) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            String pkg = app.getPackageName();
            StringBuilder script = new StringBuilder();
            script.append("id; ");
            if (apply) {
                for (String permission : PERMISSIONS) {
                    script.append("pm grant ").append(pkg).append(' ')
                            .append(permission).append(" 2>&1; ");
                }
                for (String permission : SIGNATURE_PERMISSIONS) {
                    script.append("echo grant-").append(permission)
                            .append("; pm grant ").append(pkg).append(' ')
                            .append(permission).append(" 2>&1; ");
                }
                for (String op : APPOPS) {
                    script.append("cmd appops set ").append(pkg).append(' ')
                            .append(op).append(" allow 2>&1; ");
                }
                script.append("dumpsys deviceidle whitelist +").append(pkg)
                        .append(" 2>&1; ");
                script.append("cmd activity set-standby-bucket ")
                        .append(pkg).append(" active 2>&1; ");
                script.append("cmd appops get ").append(pkg).append(" 2>&1; ");
            } else {
                script.append("cmd appops reset ").append(pkg).append(" 2>&1; ");
                script.append("dumpsys deviceidle whitelist -").append(pkg)
                        .append(" 2>&1; ");
                script.append("cmd activity set-standby-bucket ")
                        .append(pkg).append(" working_set 2>&1; ");
            }
            script.append("echo AIRSIM_ROOT_ENHANCE_DONE");
            SuResult result = runSu(script.toString(), 60);
            boolean ok = result.code == 0
                    && result.out.contains("AIRSIM_ROOT_ENHANCE_DONE")
                    && result.out.contains("uid=0");
            DebugLog.log(app, "root-enhance", (apply ? "apply" : "restore")
                    + " ok=" + ok + " code=" + result.code
                    + " out=" + summarize(result.out));
            if (ok) {
                prefs(app).edit().putBoolean(KEY_APPLIED, apply).apply();
            }
            String message = ok
                    ? (apply ? "root 增强已应用（权限+后台白名单）"
                             : "root 增强已还原")
                    : "root 增强失败（su 未授权或命令被拒），详见调试日志";
            new Handler(Looper.getMainLooper()).post(
                    () -> callback.onDone(ok, message));
        }, "airsim-root-enhance").start();
    }

    private static String summarize(String out) {
        if (out == null) return "";
        String flat = out.replaceAll("\\s+", " ").trim();
        return flat.length() > 600 ? flat.substring(0, 600) + "…" : flat;
    }

    private static final class SuResult {
        final int code;
        final String out;
        SuResult(int code, String out) {
            this.code = code;
            this.out = out == null ? "" : out;
        }
    }

    private static SuResult runSu(String script, int timeoutSec) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true).start();
            Process running = process;
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = running.getInputStream()) {
                    byte[] chunk = new byte[8192];
                    int read;
                    while ((read = in.read(chunk)) > 0) {
                        synchronized (buffer) {
                            buffer.write(chunk, 0, read);
                        }
                    }
                } catch (Exception ignored) {}
            }, "airsim-su-enhance-reader");
            reader.start();
            boolean done = process.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                process.destroyForcibly();
                return new SuResult(-1, "");
            }
            reader.join(2_000);
            String out;
            synchronized (buffer) {
                out = buffer.toString(StandardCharsets.UTF_8.name());
            }
            return new SuResult(process.exitValue(), out);
        } catch (Exception error) {
            if (process != null) process.destroyForcibly();
            return new SuResult(-1, "");
        }
    }
}
