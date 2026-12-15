package com.airsim.remote;

import android.app.Application;

public final class RemoteApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // v44: persist uncaught-exception stack traces to the debug
        // log synchronously before the process dies, so a crash can
        // be diagnosed from the exported log (5 taps on 关于).
        Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                DebugLog.logCrash(this, thread, error);
            } catch (Throwable ignored) {
                // Never mask the original crash.
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
        Ui.applyTheme(this);
        DebugLog.log(this, "app", "process start");
        CallNotifier.ensureChannels(this);
    }
}
