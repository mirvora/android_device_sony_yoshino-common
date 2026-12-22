package com.sonymobile.customizationselector;

import android.app.Application;

/**
 * Persistent application entry point ensuring the kernel sim_detect tray
 * observer stays active from early boot without being evicted by LMKD.
 */
public class CustomizationSelectorApplication extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        SimTrayObserver.ensureStarted(this);
    }
}
