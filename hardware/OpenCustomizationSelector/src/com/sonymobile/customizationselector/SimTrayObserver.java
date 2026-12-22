package com.sonymobile.customizationselector;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.UEventObserver;
import android.telephony.TelephonyManager;

/**
 * Observes Sony's kernel sim_detect switch uevents so physically closing the
 * SIM tray triggers a modem-only reprobe (zero Android reboot).
 *
 * On Yoshino hardware the sim_detect GPIO is wired only to the AP and not to
 * the modem UICC presence pin. After a physical tray removal/reinsertion the
 * modem continues reporting stale SIM_STATE_READY until its next UICC APDU
 * fails with CARD_IO_ERROR ("Invalid SIM"). Unconditionally cycling the modem
 * subsystem on SWITCH_STATE=2 (physical OPEN -> CLOSED transition) ensures the
 * UICC slot is powered cleanly for the newly inserted card (or transitions
 * cleanly to ABSENT if the tray was closed empty).
 */
public final class SimTrayObserver extends UEventObserver {

    private static final String TAG = "SimTrayObserver";
    private static final String UEVENT_MATCH = "DEVPATH=/devices/virtual/switch/sim_detect";
    private static final String STATE_SIM_REMOVED = "1";
    private static final String STATE_SIM_INSERTED = "2";
    private static final long REPROBE_DEBOUNCE_MS = 250L;
    private static final long REPROBE_RETRY_DELAY_MS = 2000L;
    private static final int MAX_REPROBE_RETRIES = 30;

    private static SimTrayObserver sInstance;

    private final Context mAppContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private int mRetryCount;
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
        } catch (Exception e) {
            CSLog.e(TAG, "Failed to start sim_detect UEventObserver", e);
        }
    }

    @Override
    public void onUEvent(UEvent event) {
        if (event == null) {
            return;
        }
        final String state = event.get("SWITCH_STATE");
        CSLog.d(TAG, "sim_detect uevent SWITCH_STATE=" + state);
        mHandler.post(() -> handleTrayState(state));
    }

    private void handleTrayState(String state) {
        if (STATE_SIM_REMOVED.equals(state)) {
            mHandler.removeCallbacks(mReprobeRunnable);
            mRetryCount = 0;
        } else if (STATE_SIM_INSERTED.equals(state)) {
            mHandler.removeCallbacks(mReprobeRunnable);
            mRetryCount = 0;
            ModemHotApplier.beginCarrierNetworkChange(mAppContext);
            mHandler.postDelayed(mReprobeRunnable, REPROBE_DEBOUNCE_MS);
        }
    }

    private void checkAndReprobeSim() {
        if (!ModemHotApplier.canHotApply(mAppContext) || ModemHotApplier.isApplying()) {
            if (mRetryCount < MAX_REPROBE_RETRIES) {
                mRetryCount++;
                CSLog.d(TAG, "Deferring SIM tray reprobe (busy/not ready), retry "
                        + mRetryCount + "/" + MAX_REPROBE_RETRIES);
                mHandler.postDelayed(mReprobeRunnable, REPROBE_RETRY_DELAY_MS);
            } else {
                CSLog.w(TAG, "Giving up deferred SIM tray reprobe after "
                        + MAX_REPROBE_RETRIES + " retries");
                mRetryCount = 0;
            }
            return;
        }
        mRetryCount = 0;
        TelephonyManager tm = mAppContext.getSystemService(TelephonyManager.class);
        int simState = (tm != null) ? tm.getSimState() : TelephonyManager.SIM_STATE_UNKNOWN;
        CSLog.i(TAG, "SIM tray closed (current simState=" + simState
                + "); reprobing UICC without reboot");
        ModemHotApplier.reprobeSimAsync(mAppContext);
    }
}
