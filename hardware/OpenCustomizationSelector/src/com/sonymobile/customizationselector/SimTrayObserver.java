package com.sonymobile.customizationselector;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.UEventObserver;
import android.telephony.TelephonyManager;

/**
 * Observes Sony's kernel sim_detect switch uevents so physically closing the
 * SIM tray with a new SIM triggers a modem-only reprobe (zero Android reboot)
 * whenever the UICC remains ABSENT/UNKNOWN.
 */
public final class SimTrayObserver extends UEventObserver {

    private static final String TAG = "SimTrayObserver";
    private static final String UEVENT_MATCH = "DEVPATH=/devices/virtual/switch/sim_detect";
    private static final String STATE_SIM_INSERTED = "2";
    private static final long REPROBE_DEBOUNCE_MS = 1500L;

    private static SimTrayObserver sInstance;

    private final Context mAppContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mReprobeRunnable = this::checkAndReprobeSim;

    private SimTrayObserver(Context appContext) {
        mAppContext = appContext;
    }

    public static synchronized void ensureStarted(Context context) {
        if (sInstance != null || context == null) {
            return;
        }
        try {
            SimTrayObserver observer = new SimTrayObserver(context.getApplicationContext());
            observer.startObserving(UEVENT_MATCH);
            sInstance = observer;
            CSLog.i(TAG, "Started observing sim_detect uevents");
        } catch (Throwable t) {
            CSLog.e(TAG, "Failed to start sim_detect UEventObserver", t);
        }
    }

    @Override
    public void onUEvent(UEvent event) {
        if (event == null) {
            return;
        }
        String state = event.get("SWITCH_STATE");
        CSLog.d(TAG, "sim_detect uevent SWITCH_STATE=" + state);
        if (STATE_SIM_INSERTED.equals(state)) {
            mHandler.removeCallbacks(mReprobeRunnable);
            mHandler.postDelayed(mReprobeRunnable, REPROBE_DEBOUNCE_MS);
        }
    }

    private void checkAndReprobeSim() {
        if (!ModemHotApplier.canHotApply(mAppContext) || ModemHotApplier.isApplying()) {
            CSLog.d(TAG, "Skipping SIM tray reprobe (not ready or apply in progress)");
            return;
        }
        TelephonyManager tm = mAppContext.getSystemService(TelephonyManager.class);
        int simState = (tm != null) ? tm.getSimState() : TelephonyManager.SIM_STATE_UNKNOWN;
        if (simState != TelephonyManager.SIM_STATE_ABSENT
                && simState != TelephonyManager.SIM_STATE_UNKNOWN) {
            CSLog.d(TAG, "SIM already detected (state=" + simState + "); no reprobe needed");
            return;
        }
        CSLog.i(TAG, "SIM tray closed with simState=" + simState
                + "; cycling modem subsystem to detect newly inserted SIM without reboot");
        ModemHotApplier.reprobeSimAsync(mAppContext);
    }
}
