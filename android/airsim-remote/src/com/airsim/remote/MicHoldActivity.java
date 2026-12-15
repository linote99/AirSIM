package com.airsim.remote;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * v49: transparent trampoline so the app is briefly in the
 * foreground (visible window) while the microphone foreground
 * service is established. On ColorOS the microphone FGS type is
 * rejected from the background ("app must be in the eligible
 * state") even during an active Telecom call, and the phoneCall
 * fallback has its mic silenced by the OS (uplink all zero).
 * A visible activity satisfies the eligible-state requirement;
 * once the mic FGS is up it is not revoked when we finish.
 * Stays at most ~2 seconds so it does not cover the system
 * in-call UI for long.
 */
public final class MicHoldActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long startedAt;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        startedAt = System.currentTimeMillis();
        DebugLog.log(this, "audio", "mic trampoline created");
    }

    @Override protected void onResume() {
        super.onResume();
        DebugLog.log(this, "audio", "mic trampoline resumed, upgrading FGS");
        CallAudioService.prewarm(this);
        poll();
    }

    private void poll() {
        handler.postDelayed(() -> {
            boolean mic = CallAudioService.micForeground();
            long waited = System.currentTimeMillis() - startedAt;
            if (mic || waited > 2000) {
                DebugLog.log(this, "audio", "mic trampoline finishing"
                        + " micForeground=" + mic + " waitedMs=" + waited);
                finish();
                overridePendingTransition(0, 0);
            } else {
                // Keep asking the service to retry the upgrade
                // while we are visible.
                CallAudioService.prewarm(this);
                poll();
            }
        }, 200);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
