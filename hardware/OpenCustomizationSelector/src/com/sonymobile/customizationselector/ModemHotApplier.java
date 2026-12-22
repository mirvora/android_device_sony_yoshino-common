package com.sonymobile.customizationselector;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Applies a queued Sony modem configuration live without rebooting Android,
 * without toggling Aeroplane Mode, and without disabling Wi-Fi or Bluetooth.
 *
 * For physical SIM tray insertions, attempts a UICC-only power cycle via
 * {@link TelephonyManager#setSimPowerStateForSlot} first (zero MPSS reset and
 * zero Wi-Fi interruption), falling back to a modem-subsystem reprobe only if
 * the UICC remains unreadable.
 */
public final class ModemHotApplier {

    private static final String TAG = "ModemHotApplier";

    private static final String PROP_BOOT_COMPLETED = "sys.boot_completed";
    private static final String PROP_HOT_APPLY_REQ = "sys.somc.modem.hot_apply_req";
    private static final String PROP_HOT_APPLY_STATE = "vendor.somc.modem.hot_apply_state";
    private static final String STATE_IDLE = "idle";
    private static final String STATE_APPLY = "apply";
    private static final String STATE_REPROBE = "reprobe";
    private static final String STATE_DONE = "done";

    private static final long UICC_POWER_TIMEOUT_MS = 4000;
    private static final long UICC_POWER_OFF_HOLD_MS = 500;
    private static final long UICC_POWER_UP_INITIAL_DELAY_MS = 1000;
    private static final long UICC_SETTLE_TIMEOUT_MS = 3500;
    private static final long UICC_SETTLE_POLL_MS = 250;
    private static final long INIT_HOT_APPLY_TIMEOUT_MS = 15000;
    private static final long INIT_POLL_INTERVAL_MS = 100;
    private static final long MODEM_BOOT_SETTLE_MS = 1800;
    private static final long REPROBE_SETTLE_MS = 800;

    private static final AtomicBoolean sApplying = new AtomicBoolean(false);
    private static final AtomicBoolean sPendingEvaluation = new AtomicBoolean(false);

    public interface Callback {
        void onComplete(boolean success);
    }

    private ModemHotApplier() {
    }

    public static boolean isApplying() {
        return sApplying.get();
    }

    public static void markPendingEvaluation() {
        sPendingEvaluation.set(true);
    }

    private static void triggerPendingEvaluationIfNeeded(Context appContext) {
        if (sPendingEvaluation.getAndSet(false)) {
            CSLog.i(TAG, "Re-triggering deferred carrier bundle evaluation after modem operation");
            try {
                Intent service = new Intent(appContext, CustomizationSelectorService.class);
                service.setAction("evaluate_action");
                appContext.startService(service);
            } catch (Exception e) {
                CSLog.w(TAG, "Failed to start deferred carrier bundle evaluation: " + e);
            }
        }
    }

    public static boolean isCallActive(Context context) {
        TelephonyManager tm = context.getSystemService(TelephonyManager.class);
        return tm != null && tm.getCallState() != TelephonyManager.CALL_STATE_IDLE;
    }

    public static boolean canHotApply(Context context) {
        return "1".equals(SystemProperties.get(PROP_BOOT_COMPLETED, "0"))
                && !isCallActive(context);
    }

    public static void applyAsync(Context context, String expectedModemPath, Callback callback) {
        final Context appContext = context.getApplicationContext();
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            boolean result = applySync(appContext, expectedModemPath);
            if (callback != null) {
                mainHandler.post(() -> callback.onComplete(result));
            }
        }, "ModemHotApplier").start();
    }

    /**
     * Reprobes the SIM slot after a physical tray insertion without rebooting
     * Android and without toggling Aeroplane Mode, Wi-Fi, or Bluetooth.
     */
    public static void reprobeSimAsync(Context context) {
        final Context appContext = context.getApplicationContext();
        new Thread(() -> reprobeSimSync(appContext), "ModemSimReprobe").start();
    }

    private static void reprobeSimSync(Context appContext) {
        if (!canHotApply(appContext)) {
            return;
        }
        if (!sApplying.compareAndSet(false, true)) {
            CSLog.w(TAG, "Modem operation already in progress; skipping SIM reprobe");
            return;
        }

        sPendingEvaluation.set(false);

        try {
            if (tryUiccPowerCycle(appContext)) {
                CSLog.i(TAG, "Zero-disruption UICC power cycle succeeded");
                return;
            }

            CSLog.i(TAG, "UICC power cycle did not settle; falling back to modem subsystem reprobe");
            if (!STATE_IDLE.equals(SystemProperties.get(PROP_HOT_APPLY_REQ, STATE_IDLE))) {
                SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
                sleepUninterruptibly(INIT_POLL_INTERVAL_MS);
            }
            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_REPROBE);
            if (!waitForInitDone()) {
                CSLog.e(TAG, "Timed out waiting for init SIM reprobe completion (state="
                        + SystemProperties.get(PROP_HOT_APPLY_STATE, "") + ")");
            } else {
                CSLog.i(TAG, "Init SIM reprobe completed");
            }
            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
            sleepUninterruptibly(REPROBE_SETTLE_MS);
        } catch (Exception e) {
            CSLog.e(TAG, "Exception during SIM reprobe", e);
        } finally {
            try {
                if (!STATE_IDLE.equals(SystemProperties.get(PROP_HOT_APPLY_REQ, STATE_IDLE))) {
                    SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
                }
            } catch (Exception ignored) {
            }
            sApplying.set(false);
            triggerPendingEvaluationIfNeeded(appContext);
        }
    }

    /**
     * Cycles UICC slot power via RIL setSimCardPower (qcril_qmi_uim_power_down /
     * qcril_qmi_uim_power_up) without restarting MPSS.
     */
    private static boolean tryUiccPowerCycle(Context appContext) {
        TelephonyManager tm = appContext.getSystemService(TelephonyManager.class);
        if (tm == null) {
            return false;
        }
        int slotCount = Math.max(1, tm.getActiveModemCount());
        boolean allSlotsSettled = true;

        for (int slot = 0; slot < slotCount; slot++) {
            int downResult = setSimPowerStateSync(tm, slot, TelephonyManager.CARD_POWER_DOWN);
            CSLog.d(TAG, "UICC slot " + slot + " CARD_POWER_DOWN result=" + downResult);
            if (downResult != TelephonyManager.SET_SIM_POWER_STATE_SUCCESS
                    && downResult != TelephonyManager.SET_SIM_POWER_STATE_ALREADY_IN_STATE) {
                allSlotsSettled = false;
                continue;
            }

            sleepUninterruptibly(UICC_POWER_OFF_HOLD_MS);

            int upResult = setSimPowerStateSync(tm, slot, TelephonyManager.CARD_POWER_UP);
            CSLog.d(TAG, "UICC slot " + slot + " CARD_POWER_UP result=" + upResult);
            if (upResult == TelephonyManager.SET_SIM_POWER_STATE_NOT_SUPPORTED
                    || upResult == TelephonyManager.SET_SIM_POWER_STATE_MODEM_ERROR
                    || upResult < 0) {
                allSlotsSettled = false;
                continue;
            }

            if (!waitForSlotSettled(tm, slot)) {
                CSLog.w(TAG, "UICC slot " + slot + " did not settle cleanly after power cycle"
                        + " (state=" + tm.getSimState(slot) + ")");
                allSlotsSettled = false;
            }
        }
        return allSlotsSettled;
    }

    private static int setSimPowerStateSync(TelephonyManager tm, int slotIndex, int powerState) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicInteger result = new AtomicInteger(-1);
        try {
            tm.setSimPowerStateForSlot(slotIndex, powerState, Runnable::run, res -> {
                result.set(res != null ? res : -1);
                latch.countDown();
            });
            if (!latch.await(UICC_POWER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                CSLog.w(TAG, "Timed out waiting for setSimPowerStateForSlot("
                        + slotIndex + ", " + powerState + ")");
                return -1;
            }
            return result.get();
        } catch (Exception e) {
            CSLog.w(TAG, "setSimPowerStateForSlot failed: " + e);
            return -1;
        }
    }

    private static boolean waitForSlotSettled(TelephonyManager tm, int slotIndex) {
        sleepUninterruptibly(UICC_POWER_UP_INITIAL_DELAY_MS);
        long deadline = SystemClock.elapsedRealtime() + UICC_SETTLE_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            int state = tm.getSimState(slotIndex);
            if (isCardActiveSimState(state)) {
                CSLog.d(TAG, "UICC slot " + slotIndex + " settled to active state=" + state);
                return true;
            }
            sleepUninterruptibly(UICC_SETTLE_POLL_MS);
        }
        int finalState = tm.getSimState(slotIndex);
        boolean settled = isCardActiveSimState(finalState)
                || finalState == TelephonyManager.SIM_STATE_ABSENT;
        if (settled) {
            CSLog.d(TAG, "UICC slot " + slotIndex + " settled to final state=" + finalState);
        }
        return settled;
    }

    private static boolean isCardActiveSimState(int simState) {
        return simState == TelephonyManager.SIM_STATE_READY
                || simState == TelephonyManager.SIM_STATE_PIN_REQUIRED
                || simState == TelephonyManager.SIM_STATE_PUK_REQUIRED
                || simState == TelephonyManager.SIM_STATE_NETWORK_LOCKED;
    }

    /**
     * Synchronously hot-applies the modem configuration queued in MiscTA.
     * Must not be called on the main thread.
     *
     * Does not toggle Aeroplane Mode, Wi-Fi, or Bluetooth; kernel icnss/qcacld
     * SSR transparently recovers the MPSS WLAN PD whilst Android keeps Wi-Fi
     * enabled and Bluetooth stays completely uninterrupted.
     *
     * @param context           application or service context
     * @param expectedModemPath optional full path expected in modem_switcher_status
     * @return true if modem_switcher succeeded and the modem was restarted cleanly
     */
    public static boolean applySync(Context context, String expectedModemPath) {
        if (!"1".equals(SystemProperties.get(PROP_BOOT_COMPLETED, "0"))) {
            CSLog.w(TAG, "System boot not complete; cannot hot-apply modem");
            return false;
        }
        if (isCallActive(context)) {
            CSLog.w(TAG, "Active voice call detected; deferring modem hot-apply");
            return false;
        }
        if (!sApplying.compareAndSet(false, true)) {
            CSLog.w(TAG, "Modem hot-apply already in progress");
            return false;
        }

        sPendingEvaluation.set(false);
        final Context appContext = context.getApplicationContext();
        boolean success = false;

        try {
            CSLog.i(TAG, "Starting zero-reboot hot modem apply (no Aeroplane Mode / Wi-Fi / BT toggle)");

            // Reset request/state cleanly before issuing a new apply trigger so
            // init always observes a fresh transition to "apply".
            if (!STATE_IDLE.equals(SystemProperties.get(PROP_HOT_APPLY_REQ, STATE_IDLE))) {
                SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
                sleepUninterruptibly(INIT_POLL_INTERVAL_MS);
            }

            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_APPLY);
            if (!waitForInitDone()) {
                CSLog.e(TAG, "Timed out waiting for init modem hot-apply completion (state="
                        + SystemProperties.get(PROP_HOT_APPLY_STATE, "") + ")");
                return false;
            }
            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);

            success = verifyModemApplied(expectedModemPath);
            CSLog.i(TAG, "Init hot-apply completed; verification=" + success);

            sleepUninterruptibly(MODEM_BOOT_SETTLE_MS);
            return success;
        } catch (Exception e) {
            CSLog.e(TAG, "Exception during hot modem apply", e);
            return false;
        } finally {
            try {
                if (!STATE_IDLE.equals(SystemProperties.get(PROP_HOT_APPLY_REQ, STATE_IDLE))) {
                    SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
                }
            } catch (Exception e) {
                CSLog.w(TAG, "Failed to reset hot-apply request property to idle: " + e);
            }

            sApplying.set(false);
            if (success) {
                try {
                    EventReceiver.notifyStatus(appContext);
                } catch (Exception e) {
                    CSLog.w(TAG, "Failed to update status notification: " + e);
                }
            }
            triggerPendingEvaluationIfNeeded(appContext);
        }
    }

    private static boolean waitForInitDone() {
        long deadline = SystemClock.elapsedRealtime() + INIT_HOT_APPLY_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (STATE_DONE.equals(SystemProperties.get(PROP_HOT_APPLY_STATE, ""))) {
                return true;
            }
            sleepUninterruptibly(INIT_POLL_INTERVAL_MS);
        }
        return STATE_DONE.equals(SystemProperties.get(PROP_HOT_APPLY_STATE, ""));
    }

    private static boolean verifyModemApplied(String expectedModemPath) {
        ModemSwitcher switcher = new ModemSwitcher();
        if (!switcher.isModemStatusSuccess()) {
            CSLog.e(TAG, "modem_switcher_status did not report success");
            return false;
        }
        if (TextUtils.isEmpty(expectedModemPath)) {
            return true;
        }
        try {
            String current = ModemSwitcher.getCurrentModemConfig();
            boolean matches = expectedModemPath.equalsIgnoreCase(current);
            CSLog.d(TAG, "verifyModemApplied: expected=" + expectedModemPath + ", current=" + current);
            return matches;
        } catch (IOException e) {
            CSLog.e(TAG, "Unable to read current modem after hot-apply", e);
            return false;
        }
    }

    private static void sleepUninterruptibly(long millis) {
        long end = SystemClock.elapsedRealtime() + millis;
        while (true) {
            long remaining = end - SystemClock.elapsedRealtime();
            if (remaining <= 0) {
                return;
            }
            try {
                Thread.sleep(remaining);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
