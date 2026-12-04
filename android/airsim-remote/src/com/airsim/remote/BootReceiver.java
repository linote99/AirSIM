package com.airsim.remote;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restore the foreground poller after reboot when a host is paired. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (new HostStore(context).active() != null) {
            RemoteConnectionService.start(context);
        }
    }
}
