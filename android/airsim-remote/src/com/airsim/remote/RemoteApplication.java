package com.airsim.remote;

import android.app.Application;

public final class RemoteApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Ui.applyTheme(this);
        CallNotifier.ensureChannels(this);
    }
}
