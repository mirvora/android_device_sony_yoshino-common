package com.sonymobile.customizationselector;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Applies a queued Sony modem configuration live without rebooting Android.
 *
 * Coordinates Wi-Fi (icnss WLAN PD hosted inside MPSS) and Aeroplane Mode
 * pre-detach around the init-driven modem_switcher state machine, and always
 * restores connectivity state even if an error occurs.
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

    private static final long WIFI_DISABLE_TIMEOUT_MS = 3000;
    private static final long WIFI_ENABLE_ATTEMPT_TIMEOUT_MS = 3500;
    private static final long WIFI_ENABLE_RETRY_DELAY_MS = 2000;
    private static final int WIFI_ENABLE_MAX_ATTEMPTS = 3;
    private static final long PRE_DETACH_DELAY_MS = 1000;
    private static final long INIT_HOT_APPLY_TIMEOUT_MS = 15000;
    private static final long INIT_POLL_INTERVAL_MS = 100;
    private static final long MODEM_BOOT_SETTLE_MS = 1800;
    private static final long REPROBE_SETTLE_MS = 800;
    private static final long WLAN_FW_MIN_SETTLE_MS = 8500;
    private static final long WLAN_RESTART_CALLBACK_TIMEOUT_MS = 9000;
    private static final long AIRPLANE_RESTORE_TIMEOUT_MS = 3000;
    private static final long AIRPLANE_RESTORE_POLL_MS = 50;
    private static final long AIRPLANE_SETTINGS_FLUSH_MS = 600;

    private static final AtomicBoolean sApplying = new AtomicBoolean(false);
    private static final AtomicBoolean sPendingWifiRestore = new AtomicBoolean(false);
    private static final AtomicBoolean sPendingEvaluation = new AtomicBoolean(false);
    private static final AtomicInteger sOperationGeneration = new AtomicInteger(0);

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
     * Cycles only the modem subsystem (vendor.per_mgr) without flashing a new
     * modem image so the UICC powers up and detects a physically hot-inserted
     * SIM card without rebooting Android.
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

        final int opGen = sOperationGeneration.incrementAndGet();
        sPendingEvaluation.set(false);
        final WifiManager wifiManager = appContext.getSystemService(WifiManager.class);
        final boolean wifiWasEnabled = (wifiManager != null && wifiManager.isWifiEnabled())
                || sPendingWifiRestore.getAndSet(false);
        long doneElapsedMs = 0;

        try {
            CSLog.i(TAG, "Starting zero-reboot SIM reprobe (wifiWasEnabled=" + wifiWasEnabled + ")");
            if (wifiWasEnabled && wifiManager != null && wifiManager.isWifiEnabled()) {
                disableWifiAndWait(appContext, wifiManager);
            }
            if (wifiWasEnabled) {
                sPendingWifiRestore.set(true);
            }

            if (!STATE_IDLE.equals(SystemProperties.get(PROP_HOT_APPLY_REQ, STATE_IDLE))) {
                SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);
                sleepUninterruptibly(INIT_POLL_INTERVAL_MS);
            }
            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_REPROBE);
            if (!waitForInitDone()) {
                CSLog.e(TAG, "Timed out waiting for init SIM reprobe completion (state="
                        + SystemProperties.get(PROP_HOT_APPLY_STATE, "") + ")");
            } else {
                doneElapsedMs = SystemClock.elapsedRealtime();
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
            // Release sApplying BEFORE waiting for WLAN settle so CARRIER_CONFIG_CHANGED
            // from the newly detected SIM can immediately hot-swap the carrier modem.
            sApplying.set(false);
            triggerPendingEvaluationIfNeeded(appContext);
        }

        if (wifiWasEnabled && wifiManager != null) {
            final long completedAt = doneElapsedMs;
            new Thread(() -> {
                if (completedAt > 0) {
                    long remaining = WLAN_FW_MIN_SETTLE_MS
                            - (SystemClock.elapsedRealtime() - completedAt);
                    if (remaining > 0) {
                        sleepUninterruptibly(remaining);
                    }
                }
                // Only restore Wi-Fi here if no newer modem operation took over.
                if (sOperationGeneration.get() == opGen
                        && !sApplying.get()
                        && sPendingWifiRestore.compareAndSet(true, false)) {
                    enableWifiWithRetry(appContext, wifiManager, opGen);
                }
            }, "ModemSimReprobeWifiRestore").start();
        }
    }

    /**
     * Synchronously hot-applies the modem configuration queued in MiscTA.
     * Must not be called on the main thread.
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

        final int opGen = sOperationGeneration.incrementAndGet();
        sPendingEvaluation.set(false);
        final Context appContext = context.getApplicationContext();
        final WifiManager wifiManager = appContext.getSystemService(WifiManager.class);
        final ConnectivityManager connectivityManager =
                appContext.getSystemService(ConnectivityManager.class);

        final boolean wifiWasEnabled = (wifiManager != null && wifiManager.isWifiEnabled())
                || sPendingWifiRestore.getAndSet(false);
        final boolean wasAirplaneMode = Settings.Global.getInt(
                appContext.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) != 0;

        boolean airplaneModeToggled = false;
        boolean success = false;
        long doneElapsedMs = 0;

        ExecutorService callbackExecutor = null;
        WifiManager.SubsystemRestartTrackingCallback restartCallback = null;
        final CountDownLatch wlanRestartedLatch = new CountDownLatch(1);

        try {
            CSLog.i(TAG, "Starting zero-reboot hot modem apply (wifiWasEnabled=" + wifiWasEnabled
                    + ", wasAirplaneMode=" + wasAirplaneMode + ")");

            if (wifiWasEnabled) {
                disableWifiAndWait(appContext, wifiManager);
                callbackExecutor = Executors.newSingleThreadExecutor();
                restartCallback = new WifiManager.SubsystemRestartTrackingCallback() {
                    @Override
                    public void onSubsystemRestarting() {
                        CSLog.d(TAG, "WLAN subsystem restarting");
                    }

                    @Override
                    public void onSubsystemRestarted() {
                        CSLog.d(TAG, "WLAN subsystem restarted");
                        wlanRestartedLatch.countDown();
                    }
                };
                try {
                    wifiManager.registerSubsystemRestartTrackingCallback(
                            callbackExecutor, restartCallback);
                } catch (Exception e) {
                    CSLog.w(TAG, "Unable to register WLAN subsystem restart callback: " + e);
                    restartCallback = null;
                }
            }

            if (!wasAirplaneMode && connectivityManager != null) {
                connectivityManager.setAirplaneMode(true);
                airplaneModeToggled = true;
                sleepUninterruptibly(PRE_DETACH_DELAY_MS);
            }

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
            doneElapsedMs = SystemClock.elapsedRealtime();
            SystemProperties.set(PROP_HOT_APPLY_REQ, STATE_IDLE);

            success = verifyModemApplied(expectedModemPath);
            CSLog.i(TAG, "Init hot-apply completed; verification=" + success);

            // Allow pil-q6v5-mss to bring the modem subsystem ONLINE before disabling Aeroplane Mode.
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

            try {
                if (airplaneModeToggled && connectivityManager != null) {
                    connectivityManager.setAirplaneMode(false);
                    waitForAirplaneModeRestored(appContext);
                }
            } catch (Exception e) {
                CSLog.e(TAG, "Failed to restore Aeroplane Mode state", e);
            }

            if (wifiWasEnabled && wifiManager != null) {
                try {
                    if (restartCallback != null && doneElapsedMs > 0) {
                        wlanRestartedLatch.await(
                                WLAN_RESTART_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    }
                    if (doneElapsedMs > 0) {
                        long elapsed = SystemClock.elapsedRealtime() - doneElapsedMs;
                        long remaining = WLAN_FW_MIN_SETTLE_MS - elapsed;
                        if (remaining > 0) {
                            sleepUninterruptibly(remaining);
                        }
                    }
                    enableWifiWithRetry(appContext, wifiManager, opGen);
                } catch (Exception e) {
                    CSLog.e(TAG, "Failed to restore Wi-Fi state", e);
                } finally {
                    if (restartCallback != null) {
                        try {
                            wifiManager.unregisterSubsystemRestartTrackingCallback(restartCallback);
                        } catch (Exception ignored) {
                        }
                    }
                    if (callbackExecutor != null) {
                        callbackExecutor.shutdownNow();
                    }
                }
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

    private static void enableWifiWithRetry(Context context, WifiManager wifiManager, int opGen) {
        for (int attempt = 1; attempt <= WIFI_ENABLE_MAX_ATTEMPTS; attempt++) {
            if (sOperationGeneration.get() != opGen) {
                CSLog.d(TAG, "Aborting Wi-Fi restore; newer modem operation started");
                return;
            }
            if (wifiManager.getWifiState() == WifiManager.WIFI_STATE_ENABLED) {
                return;
            }
            final CountDownLatch enabledLatch = new CountDownLatch(1);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    int state = intent.getIntExtra(
                            WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
                    if (state == WifiManager.WIFI_STATE_ENABLED) {
                        enabledLatch.countDown();
                    }
                }
            };
            context.registerReceiver(receiver,
                    new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION),
                    Context.RECEIVER_NOT_EXPORTED);
            try {
                wifiManager.setWifiEnabled(true);
                if (wifiManager.getWifiState() == WifiManager.WIFI_STATE_ENABLED
                        || enabledLatch.await(WIFI_ENABLE_ATTEMPT_TIMEOUT_MS,
                                TimeUnit.MILLISECONDS)) {
                    CSLog.i(TAG, "Wi-Fi restored cleanly on attempt " + attempt);
                    return;
                }
                CSLog.w(TAG, "Wi-Fi did not reach ENABLED on attempt " + attempt
                        + " (state=" + wifiManager.getWifiState() + ")");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                try {
                    context.unregisterReceiver(receiver);
                } catch (Exception ignored) {
                }
            }
            if (attempt < WIFI_ENABLE_MAX_ATTEMPTS) {
                sleepUninterruptibly(WIFI_ENABLE_RETRY_DELAY_MS);
            }
        }
    }

    private static void disableWifiAndWait(Context context, WifiManager wifiManager) {
        final CountDownLatch disabledLatch = new CountDownLatch(1);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                int state = intent.getIntExtra(
                        WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
                if (state == WifiManager.WIFI_STATE_DISABLED) {
                    disabledLatch.countDown();
                }
            }
        };
        context.registerReceiver(receiver,
                new IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION),
                Context.RECEIVER_NOT_EXPORTED);
        try {
            wifiManager.setWifiEnabled(false);
            if (wifiManager.getWifiState() != WifiManager.WIFI_STATE_DISABLED) {
                disabledLatch.await(WIFI_DISABLE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            try {
                context.unregisterReceiver(receiver);
            } catch (Exception ignored) {
            }
        }
    }

    private static void waitForAirplaneModeRestored(Context context) {
        long deadline = SystemClock.elapsedRealtime() + AIRPLANE_RESTORE_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (Settings.Global.getInt(
                    context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 0) {
                break;
            }
            sleepUninterruptibly(AIRPLANE_RESTORE_POLL_MS);
        }
        // Allow SettingsProvider's asynchronous disk writer to flush airplane_mode_on=0
        // before any fallback reboot caller invokes PowerManager.reboot().
        sleepUninterruptibly(AIRPLANE_SETTINGS_FLUSH_MS);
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
