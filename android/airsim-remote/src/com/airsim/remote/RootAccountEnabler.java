package com.airsim.remote;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Root enablement of the managed AirSIM PhoneAccount (v40).
 *
 * A managed (CAPABILITY_CALL_PROVIDER) account only becomes usable
 * after the user enables it in system calling-account settings --
 * a screen ColorOS removes, so on li's phone the v37 account could
 * never be enabled, and the v38/v39 self-managed + redirection
 * workaround is not delivered by ColorOS either. The phone has
 * root, so v40 flips the enabled flag where Telecom itself stores
 * it: phone-account-registrar-state.xml.
 *
 * Safety rules:
 * - Only the {@code <phone_account>} block containing this app's
 *   package name AND account id is touched; every other byte of
 *   the file is preserved verbatim.
 * - The file must parse as XML before and after the edit, and the
 *   phone_account block count must not change.
 * - The original is backed up (app-private copy + a .bak-airsim
 *   sibling on device) before the first edit, and the settings
 *   page offers one-tap restore.
 * - The new content is written by truncating the existing file in
 *   place ({@code cat >}), which preserves owner, mode and SELinux
 *   context of the original inode.
 * - After the edit the telecom process is killed so it re-reads
 *   the state file; if it does not come back enabled, the user is
 *   told to reboot (registrar state is loaded at boot). Killing
 *   telecom can briefly interrupt SIM call service, so this runs
 *   only from the explicit settings action / toggle-on.
 * - No root / su denied / file not found: report plainly and leave
 *   everything untouched; the app falls back to in-app dialing.
 */
public final class RootAccountEnabler {
    private static final String[] CANDIDATE_PATHS = {
            "/data/system/users/0/phone-account-registrar-state.xml",
            "/data/user_de/0/com.android.server.telecom/files/"
                    + "phone-account-registrar-state.xml",
            "/data/data/com.android.server.telecom/files/"
                    + "phone-account-registrar-state.xml",
            "/data/system/phone-account-registrar-state.xml",
    };
    private static final String PREFS = "airsim_root_enable";
    private static final String BACKUP_FILE = "registrar-backup.xml";
    private static final Pattern ACCOUNT_BLOCK = Pattern.compile(
            "<phone_account(?:\\s[^>]*)?>.*?</phone_account>",
            Pattern.DOTALL);
    private static final Pattern ENABLED_TAG = Pattern.compile(
            "<enabled>\\s*(true|false)\\s*</enabled>");

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private RootAccountEnabler() {}

    public static boolean hasBackup(Context context) {
        return new File(context.getFilesDir(), BACKUP_FILE).isFile()
                && !backupPath(context).isEmpty();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String backupPath(Context context) {
        return prefs(context).getString("backup_path", "");
    }

    /** Enable the managed account via root. Callback on main thread. */
    public static void enableAsync(Context context, Callback callback) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            Result result = enable(app);
            SystemDialer.recordDiag(app, "root", result.message);
            new Handler(Looper.getMainLooper())
                    .post(() -> callback.onDone(result.ok, result.message));
        }, "airsim-root-enable").start();
    }

    /** Restore the pre-edit registrar file via root. */
    public static void restoreAsync(Context context, Callback callback) {
        Context app = context.getApplicationContext();
        new Thread(() -> {
            Result result = restore(app);
            SystemDialer.recordDiag(app, "root", result.message);
            new Handler(Looper.getMainLooper())
                    .post(() -> callback.onDone(result.ok, result.message));
        }, "airsim-root-restore").start();
    }

    private static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private static Result enable(Context context) {
        // Sequence (v41): registration first, root modification
        // only after the account provably exists. v40 checked
        // registration via getPhoneAccount alone, which ColorOS
        // appears to filter for disabled accounts, and its four
        // hard-coded registrar paths all missed on this ROM.
        boolean registered = SystemDialer.registerAccount(context);
        sleep(800);
        registered = registered || SystemDialer.accountRegistered(context);
        if (SystemDialer.accountEnabled(context)) {
            return new Result(true, "账户已启用，无需 root 修改");
        }
        SuResult id = runSu("id", 45);
        if (id.code != 0 || !id.out.contains("uid=0")) {
            return new Result(false,
                    "未获得 root 授权（su 失败），账户未启用，已回退 APP 内拨号");
        }
        // Read-only whole-/data search: ColorOS may rename or move
        // the registrar file. Paths go to the diagnostic either way.
        java.util.List<String> registrarFiles = findRegistrarFiles(context);
        String path = pickRegistrarFile(registrarFiles, context);
        boolean inFile = !path.isEmpty();
        if (!registered && !inFile) {
            // Registration itself is the blocker; do not modify
            // anything. The register diagnostic carries the exact
            // exception / verification detail.
            return new Result(false, "账户注册未成功，未执行 root 修改。"
                    + "注册诊断：" + SystemDialer.diagDetail(context, "register")
                    + "；注册表候选文件：" + joinPaths(registrarFiles));
        }
        // Preferred enable path: Telecom's own shell command via
        // root. No file edit, no telecom kill, works wherever the
        // registrar file lives.
        String cmdDetail = tryCmdTelecomEnable(context);
        if (SystemDialer.accountEnabled(context)) {
            return new Result(true,
                    "root 启用成功（cmd telecom），系统拨号盘可选 AirSIM 账户");
        }
        if (path.isEmpty()) {
            return new Result(false, "cmd telecom 启用未生效（" + cmdDetail
                    + "），且注册表文件里没有 AirSIM 条目；候选文件："
                    + joinPaths(registrarFiles));
        }
        String original = readViaSu(path);
        if (original == null) {
            return new Result(false, "读取 " + path + " 失败，账户未启用");
        }
        String edited;
        try {
            edited = enableInXml(original, context.getPackageName(),
                    SystemDialer.accountId());
        } catch (IllegalArgumentException error) {
            return new Result(false, error.getMessage());
        }
        if (edited == null) {
            // File already says enabled; telecom just has not
            // reloaded it (e.g. edit survived but process is old).
            boolean reloaded = reloadTelecom(context);
            return new Result(reloaded, reloaded
                    ? "账户已启用（文件原本已是启用状态，已重载 telecom）"
                    : "文件已是启用状态但 telecom 未重载，请重启手机后查看");
        }
        // Backup first (only the first backup is kept, so restore
        // always returns to the true pre-edit state).
        if (!hasBackup(context)) {
            try {
                writeFile(new File(context.getFilesDir(), BACKUP_FILE),
                        original);
                prefs(context).edit().putString("backup_path", path)
                        .putLong("backup_at", System.currentTimeMillis())
                        .commit();
            } catch (Exception error) {
                return new Result(false, "备份原文件失败，已中止修改");
            }
            runSu("cp '" + path + "' '" + path + ".bak-airsim'", 20);
        }
        String writeError = writeViaSu(context, path, edited);
        if (writeError != null) return new Result(false, writeError);
        String verify = readViaSu(path);
        if (!edited.equals(verify)) {
            return new Result(false,
                    "写入后校验不一致，已保留备份，可在设置页还原");
        }
        boolean reloaded = reloadTelecom(context);
        return new Result(reloaded, reloaded
                ? "root 启用成功，系统拨号盘可选 AirSIM 账户"
                : "已写入启用状态，但 telecom 未重载，请重启手机后查看"
                        + "（备份已保留，可还原）");
    }

    private static Result restore(Context context) {
        if (!hasBackup(context)) {
            return new Result(false, "没有可还原的备份");
        }
        SuResult id = runSu("id", 45);
        if (id.code != 0 || !id.out.contains("uid=0")) {
            return new Result(false, "未获得 root 授权，无法还原");
        }
        String path = backupPath(context);
        String original;
        try {
            original = readFile(new File(context.getFilesDir(), BACKUP_FILE));
            validateXml(original);
        } catch (Exception error) {
            return new Result(false, "备份文件损坏，无法还原");
        }
        String writeError = writeViaSu(context, path, original);
        if (writeError != null) return new Result(false, writeError);
        String verify = readViaSu(path);
        if (!original.equals(verify)) {
            return new Result(false, "还原写入后校验不一致");
        }
        reloadTelecom(context);
        return new Result(true,
                "已还原 root 修改前的账户状态（如未生效请重启手机）");
    }

    // -- Registrar XML edit (pure, unit-testable) --------------------------

    /**
     * Return the registrar XML with this app's account enabled, or
     * null when it already is. Throws IllegalArgumentException with
     * a user-readable reason when the edit cannot be done safely.
     * Only the matching phone_account block changes.
     */
    static String enableInXml(String xml, String packageName,
                              String accountId) {
        validateXml(xml);
        Matcher blocks = ACCOUNT_BLOCK.matcher(xml);
        int blockCount = 0;
        int targetStart = -1;
        int targetEnd = -1;
        String target = null;
        while (blocks.find()) {
            blockCount++;
            String block = blocks.group();
            if (block.contains(accountId) && block.contains(packageName)) {
                if (target != null) {
                    throw new IllegalArgumentException(
                            "找到多个 AirSIM 账户条目，已中止修改");
                }
                target = block;
                targetStart = blocks.start();
                targetEnd = blocks.end();
            }
        }
        if (target == null) {
            throw new IllegalArgumentException(
                    "注册表里没有 AirSIM 账户条目，请先开启开关注册账户后重试");
        }
        Matcher enabled = ENABLED_TAG.matcher(target);
        String editedBlock;
        if (enabled.find()) {
            if ("true".equals(enabled.group(1))) return null;
            editedBlock = enabled.replaceFirst(
                    Matcher.quoteReplacement("<enabled>true</enabled>"));
        } else if (target.contains("enabled=\"false\"")) {
            editedBlock = target.replaceFirst("enabled=\"false\"",
                    "enabled=\"true\"");
        } else if (target.contains("enabled=\"true\"")) {
            return null;
        } else {
            int close = target.lastIndexOf("</phone_account>");
            editedBlock = target.substring(0, close)
                    + "<enabled>true</enabled>"
                    + target.substring(close);
        }
        String edited = xml.substring(0, targetStart) + editedBlock
                + xml.substring(targetEnd);
        validateXml(edited);
        int editedCount = 0;
        Matcher recount = ACCOUNT_BLOCK.matcher(edited);
        while (recount.find()) editedCount++;
        if (editedCount != blockCount) {
            throw new IllegalArgumentException(
                    "修改后账户条目数变化，已中止修改");
        }
        return edited;
    }

    private static void validateXml(String xml) {
        try {
            XmlPullParser parser = XmlPullParserFactory.newInstance()
                    .newPullParser();
            parser.setInput(new StringReader(xml));
            int event;
            do {
                event = parser.next();
            } while (event != XmlPullParser.END_DOCUMENT);
        } catch (Exception error) {
            throw new IllegalArgumentException(
                    "注册表 XML 无法解析，已中止修改");
        }
    }

    // -- su plumbing --------------------------------------------------------

    private static final class SuResult {
        final int code;
        final String out;
        SuResult(int code, String out) {
            this.code = code;
            this.out = out;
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
            }, "airsim-su-reader");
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

    /**
     * Locate registrar-state candidates: the AOSP paths first, then
     * a whole-/data search for *phone-account* (ColorOS may move or
     * rename it). Every path found is recorded in the "registrar"
     * diagnostic. Read-only.
     */
    private static java.util.List<String> findRegistrarFiles(Context context) {
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();
        StringBuilder script = new StringBuilder();
        for (String candidate : CANDIDATE_PATHS) {
            script.append("[ -f '").append(candidate)
                    .append("' ] && echo '").append(candidate).append("'; ");
        }
        SuResult candidates = runSu(script.toString(), 20);
        for (String line : candidates.out.split("\\n")) {
            String path = line.trim();
            if (path.startsWith("/")) found.add(path);
        }
        SuResult search = runSu(
                "find /data -name '*phone-account*' 2>/dev/null | head -20",
                90);
        for (String line : search.out.split("\\n")) {
            String path = line.trim();
            if (path.startsWith("/")) found.add(path);
        }
        java.util.List<String> paths = new java.util.ArrayList<>(found);
        SystemDialer.recordDiag(context, "registrar",
                paths.isEmpty() ? "未找到任何 *phone-account* 文件"
                        : joinPaths(paths));
        return paths;
    }

    /** The registrar file that actually contains this app's account
     *  entry, or "" when none does (account not registered). */
    private static String pickRegistrarFile(java.util.List<String> paths,
                                            Context context) {
        for (String path : paths) {
            if (!path.endsWith(".xml")) continue;
            SuResult grep = runSu("grep -l '" + SystemDialer.accountId()
                    + "' '" + path + "' 2>/dev/null", 20);
            if (grep.out.contains(path)) return path;
        }
        return "";
    }

    private static String joinPaths(java.util.List<String> paths) {
        if (paths.isEmpty()) return "无";
        String joined = String.join("，", paths);
        return joined.length() > 400 ? joined.substring(0, 400) + "…" : joined;
    }

    /**
     * Enable via Telecom's shell command under root
     * (set-phone-account-enabled <component> <id> [user_sn]).
     * Tries cmd/legacy forms with and without the user serial;
     * returns a short detail of what was tried and answered.
     */
    private static String tryCmdTelecomEnable(Context context) {
        String component = context.getPackageName() + "/"
                + AirSIMConnectionService.class.getName();
        String id = SystemDialer.accountId();
        String[] attempts = {
                "cmd telecom set-phone-account-enabled " + component
                        + " " + id + " 0",
                "cmd telecom set-phone-account-enabled " + component
                        + " " + id,
                "telecom set-phone-account-enabled " + component
                        + " " + id + " 0",
                "telecom set-phone-account-enabled " + component
                        + " " + id,
        };
        StringBuilder detail = new StringBuilder();
        for (String attempt : attempts) {
            SuResult result = runSu(attempt, 20);
            String out = result.out.trim().replaceAll("\\s+", " ");
            if (out.length() > 120) out = out.substring(0, 120) + "…";
            detail.append(attempt.startsWith("cmd") ? "cmd" : "telecom")
                    .append(attempt.endsWith(" 0") ? "+sn" : "")
                    .append("→").append(result.code);
            if (!out.isEmpty()) detail.append("(").append(out).append(")");
            detail.append("；");
            sleep(600);
            if (SystemDialer.accountEnabled(context)) break;
        }
        SystemDialer.recordDiag(context, "cmdtelecom", detail.toString());
        return detail.toString();
    }

    private static String readViaSu(String path) {
        SuResult result = runSu("base64 '" + path + "'", 20);
        if (result.code != 0) return null;
        try {
            byte[] bytes = Base64.getMimeDecoder().decode(
                    result.out.replaceAll("\\s", ""));
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception error) {
            return null;
        }
    }

    /** Truncate-in-place write via a cache staging file, preserving
     *  the target inode's owner/mode/SELinux context. Returns an
     *  error message, or null on success. */
    private static String writeViaSu(Context context, String path,
                                     String content) {
        File staging = new File(context.getCacheDir(),
                "registrar-staging.xml");
        try {
            writeFile(staging, content);
        } catch (Exception error) {
            return "写临时文件失败，已中止修改";
        }
        SuResult result = runSu("cat '" + staging.getAbsolutePath()
                + "' > '" + path + "'", 20);
        //noinspection ResultOfMethodCallIgnored
        staging.delete();
        return result.code == 0 ? null
                : "写入 " + path + " 失败，账户未启用";
    }

    /**
     * Kill the telecom process so it re-reads the registrar state,
     * then poll until the account shows enabled. Returns false when
     * no telecom pid was found or it did not come back enabled --
     * a reboot then settles it (state loads at boot). Deliberately
     * does NOT re-register the account here: registering against a
     * not-yet-restarted telecom would preserve its in-memory
     * disabled state and rewrite the file over our edit.
     */
    private static boolean reloadTelecom(Context context) {
        SuResult kill = runSu(
                "pid=$(pidof com.android.server.telecom); "
                        + "[ -n \"$pid\" ] && kill -9 $pid && echo killed",
                20);
        if (!kill.out.contains("killed")) {
            // Telecom may live inside system_server on this ROM;
            // only a reboot reloads the registrar then.
            return SystemDialer.accountEnabled(context);
        }
        for (int i = 0; i < 20; i++) {
            sleep(1_000);
            if (SystemDialer.accountEnabled(context)) return true;
        }
        return false;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void writeFile(File file, String content)
            throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readFile(File file) throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            return buffer.toString(StandardCharsets.UTF_8.name());
        }
    }
}
