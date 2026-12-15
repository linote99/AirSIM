package com.airsim.remote;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Persistent debug log for field diagnosis (v43).
 *
 * Written to app-private storage (files/debug/airsim-debug.log),
 * timestamped, size-capped with one rotated backup. Exported by
 * tapping the settings "关于" card five times (SAF save dialog).
 *
 * Privacy: phone numbers are masked (first 3 / last 2 kept) and
 * secret/token/password/key values are redacted before writing;
 * SMS bodies and call audio are never logged.
 */
public final class DebugLog {
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final ExecutorService WRITER =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "airsim-debug-log");
                thread.setDaemon(true);
                return thread;
            });
    private static final Pattern LONG_DIGITS =
            Pattern.compile("(?<!\\d)(\\+?\\d[\\d\\s\\-]{5,}\\d)(?!\\d)");
    private static final Pattern SECRET_PAIR = Pattern.compile(
            "(?i)(secret|token|password|passwd|api[_-]?key|authorization|cookie)"
                    + "(\\s*[:=]\\s*)(\\S+)");

    private DebugLog() {}

    public static File file(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), "debug");
        return new File(dir, "airsim-debug.log");
    }

    private static File rotated(Context context) {
        return new File(file(context).getParentFile(), "airsim-debug.log.1");
    }

    /** Queue one line; never blocks the caller, never throws. */
    public static void log(Context context, String tag, String message) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        String line = stamp() + " [" + (tag == null ? "app" : tag) + "] "
                + sanitize(message) + "\n";
        WRITER.execute(() -> append(app, line));
    }

    public static void log(Context context, String tag, String message,
                           Throwable error) {
        String detail = message == null ? "" : message;
        if (error != null) {
            detail += " | " + error.getClass().getSimpleName()
                    + (error.getMessage() == null ? ""
                            : ": " + error.getMessage());
        }
        log(context, tag, detail);
    }

    /** Synchronous crash record (v44): async writer would die with
     *  the process before flushing, which is exactly how the v43
     *  system-dial crash left no stack trace in the exported log. */
    public static void logCrash(Context context, Thread thread, Throwable error) {
        if (context == null || error == null) return;
        StringBuilder out = new StringBuilder();
        out.append(stamp()).append(" [crash] thread=")
           .append(thread == null ? "?" : thread.getName()).append("\n");
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 5) {
            out.append(stamp()).append(" [crash] ")
               .append(sanitize(current.getClass().getName() + ": "
                       + current.getMessage())).append("\n");
            for (StackTraceElement frame : current.getStackTrace()) {
                out.append(stamp()).append(" [crash]   at ")
                   .append(sanitize(frame.toString())).append("\n");
            }
            current = current.getCause();
            if (current != null) out.append(stamp()).append(" [crash] caused by:\n");
        }
        append(context.getApplicationContext(), out.toString());
    }

    /** Mask a phone number for logging: 138****1234 style. */
    public static String mask(String number) {
        if (number == null) return "";
        String digits = number.replaceAll("[^0-9+]", "");
        if (digits.length() <= 5) return digits;
        return digits.substring(0, 3) + "****"
                + digits.substring(digits.length() - 2);
    }

    static String sanitize(String message) {
        if (message == null) return "";
        String text = SECRET_PAIR.matcher(message).replaceAll("$1$2***");
        Matcher matcher = LONG_DIGITS.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String digits = matcher.group(1).replaceAll("[^0-9+]", "");
            String masked = digits.length() >= 7 ? mask(digits) : digits;
            matcher.appendReplacement(out, Matcher.quoteReplacement(masked));
        }
        matcher.appendTail(out);
        return out.toString().replace('\n', ' ').replace('\r', ' ');
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(new Date());
    }

    private static synchronized void append(Context context, String line) {
        try {
            File target = file(context);
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (target.exists() && target.length() > MAX_BYTES) {
                File old = rotated(context);
                if (old.exists()) old.delete();
                target.renameTo(old);
            }
            try (FileOutputStream stream = new FileOutputStream(target, true)) {
                stream.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException ignored) {
            // Logging must never break the feature being logged.
        }
    }

    /**
     * Flush pending lines, then copy rotated + current log (with a
     * header) into the export stream. Returns bytes written.
     */
    public static long exportTo(Context context, OutputStream out)
            throws IOException {
        // Barrier: a no-op task after all queued writes.
        try {
            WRITER.submit(() -> {}).get();
        } catch (Exception ignored) {
            // Fall through and export whatever is on disk.
        }
        String header = "AirSIM debug log exported " + stamp() + "\n"
                + "device=" + Build.MANUFACTURER + " " + Build.MODEL
                + " android=" + Build.VERSION.RELEASE
                + " sdk=" + Build.VERSION.SDK_INT + "\n"
                + "numbers masked, secrets redacted\n\n";
        long written = 0;
        byte[] headerBytes = header.getBytes(StandardCharsets.UTF_8);
        out.write(headerBytes);
        written += headerBytes.length;
        written += copy(rotated(context), out);
        written += copy(file(context), out);
        out.flush();
        return written;
    }

    private static long copy(File source, OutputStream out) throws IOException {
        if (!source.exists()) return 0;
        long written = 0;
        byte[] buffer = new byte[8192];
        try (FileInputStream stream = new FileInputStream(source)) {
            int read;
            while ((read = stream.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                written += read;
            }
        }
        return written;
    }

    public static String exportFileName() {
        return "airsim-debug-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                        .format(new Date())
                + ".log";
    }
}
