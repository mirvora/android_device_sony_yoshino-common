/*
 * Copyright (c) 2020, Shashank Verma (shank03) <shashank.verma2002@gmail.com>
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 */

package com.yoshino.parts;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemProperties;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.widget.Toast;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import static com.yoshino.parts.Constants.*;

public class DeviceSettingsFragment extends SettingsBasePreferenceFragment
        implements Preference.OnPreferenceChangeListener {

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.device_settings, rootKey);

        Context context = requireContext();

        ListPreference perfPref = findPreference(PERF_PROFILE);
        if (perfPref != null) {
            String activeProfile = currentPerfProfile(perfPref);
            perfPref.setValue(activeProfile);
            updatePerfSummary(perfPref, activeProfile);
            perfPref.setOnPreferenceChangeListener(this);
        }

        SwitchPreferenceCompat glovePref = findPreference(GLOVE_MODE);
        if (glovePref != null) {
            glovePref.setChecked(
                    Settings.System.getInt(context.getContentResolver(), GLOVE_MODE, 0) == 1);
            glovePref.setOnPreferenceChangeListener(this);
        }

        SwitchPreferenceCompat smartStaminaPref = findPreference(SMART_STAMINA_MODE);
        if (smartStaminaPref != null) {
            smartStaminaPref.setChecked(
                    Settings.System.getInt(context.getContentResolver(), SMART_STAMINA_MODE, 0) == 1);
            smartStaminaPref.setOnPreferenceChangeListener(this);
        }

        String vendorDevice = SystemProperties.get("ro.product.vendor.device", "");
        if (vendorDevice.startsWith("lilac") || vendorDevice.startsWith("poplar")) {
            ListPreference nfcPref = findPreference(NFC_VARIANT);
            if (nfcPref != null) {
                String variant = SystemProperties.get(NFC_VARIANT_PROP, "auto");
                if (nfcPref.findIndexOfValue(variant) < 0) {
                    variant = "auto";
                }
                nfcPref.setValue(variant);
                updateNfcSummary(nfcPref, variant);
                nfcPref.setOnPreferenceChangeListener(this);
            }
        } else {
            Preference nfcCategory = findPreference("nfc");
            if (nfcCategory != null) {
                getPreferenceScreen().removePreference(nfcCategory);
            }
        }

        ListPreference wifiBandPref = findPreference(WIFI_BAND);
        if (wifiBandPref != null) {
            String activeBand = currentWifiBand(wifiBandPref);
            wifiBandPref.setValue(activeBand);
            updateListSummary(wifiBandPref, activeBand);
            wifiBandPref.setOnPreferenceChangeListener(this);
        }

        ListPreference captivePortalPref = findPreference(CAPTIVE_PORTAL_SERVER);
        if (captivePortalPref != null) {
            String activeServer = currentCaptivePortalServer(context);
            captivePortalPref.setValue(activeServer);
            updateListSummary(captivePortalPref, activeServer);
            captivePortalPref.setOnPreferenceChangeListener(this);
        }

        SwitchPreferenceCompat notificationPref = findPreference(CS_NOTIFICATION);
        if (notificationPref != null) {
            notificationPref.setChecked(
                    Settings.System.getInt(context.getContentResolver(), CS_NOTIFICATION, 1) == 1);
            notificationPref.setOnPreferenceChangeListener(this);
        }

        Preference statusPref = findPreference(CS_STATUS);
        if (statusPref != null) {
            statusPref.setOnPreferenceClickListener(preference -> {
                preference.getContext().startActivity(new Intent().setClassName(
                        "com.sonymobile.customizationselector",
                        "com.sonymobile.customizationselector.StatusActivity"));
                return true;
            });
        }

        Preference logPref = findPreference(CS_LOG);
        if (logPref != null) {
            logPref.setOnPreferenceClickListener(preference -> {
                preference.getContext().startActivity(new Intent().setClassName(
                        "com.sonymobile.customizationselector",
                        "com.sonymobile.customizationselector.LogActivity"));
                return true;
            });
        }

        Preference msActPref = findPreference(MODEM_SWITCHER);
        if (msActPref != null) {
            msActPref.setOnPreferenceClickListener(preference -> {
                preference.getContext().startActivity(new Intent().setClassName(
                        "com.sonymobile.customizationselector",
                        "com.sonymobile.customizationselector.ModemSwitcherActivity"));
                return true;
            });
        }

        Preference slotPref = findPreference(NS_SLOT);
        SwitchPreferenceCompat nsService = findPreference(NS_SERVICE);
        if (slotPref != null && nsService != null) {
            TelephonyManager tm = context.getSystemService(TelephonyManager.class);
            if (tm != null && tm.getActiveModemCount() > 1) {
                slotPref.setVisible(true);

                int slot = Settings.System.getInt(context.getContentResolver(), NS_SLOT, -1);
                slotPref.setSummary(
                        getString(R.string.sim_slot_summary) + " "
                                + (slot == -1 ? getString(R.string.sim_slot_invalid) : (slot + 1)));

                slotPref.setOnPreferenceClickListener(preference -> {
                    int nSlot = Settings.System.getInt(context.getContentResolver(), NS_SLOT, -1);
                    switch (nSlot) {
                        case 0:
                            Settings.System.putInt(context.getContentResolver(), NS_SLOT, 1);
                            slotPref.setSummary(getString(R.string.sim_slot_summary) + " 2");
                            nsService.setEnabled(true);
                            break;
                        case 1:
                            Settings.System.putInt(context.getContentResolver(), NS_SLOT, -1);
                            slotPref.setSummary(getString(R.string.sim_slot_summary) + " "
                                    + getString(R.string.sim_slot_invalid));
                            nsService.setEnabled(false);
                            break;
                        case -1:
                            Settings.System.putInt(context.getContentResolver(), NS_SLOT, 0);
                            slotPref.setSummary(getString(R.string.sim_slot_summary) + " 1");
                            nsService.setEnabled(true);
                            break;
                    }
                    return true;
                });

                nsService.setEnabled(slot != -1);
            } else {
                slotPref.setVisible(false);
                nsService.setEnabled(true);
            }
            nsService.setChecked(
                    Settings.System.getInt(context.getContentResolver(), NS_SERVICE, 0) == 1);
            nsService.setOnPreferenceChangeListener(this);
        }

        SwitchPreferenceCompat imsPref = findPreference(CS_IMS);
        if (imsPref != null) {
            boolean imsEnabled = Settings.System.getInt(context.getContentResolver(), CS_IMS, 1) != 0;
            imsPref.setChecked(imsEnabled);
            if (notificationPref != null) {
                notificationPref.setEnabled(imsEnabled);
            }
            if (msActPref != null) {
                msActPref.setEnabled(imsEnabled);
            }
            imsPref.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean enable = (boolean) newValue;
                AlertDialog.Builder builder = new AlertDialog.Builder(preference.getContext());
                builder.setCancelable(false);
                if (!enable) {
                    builder.setTitle(R.string.ims_disable_title);
                    builder.setMessage(R.string.ims_disable_message);
                    builder.setPositiveButton(R.string.ims_disable_button, (dialogInterface, i) -> {
                        dialogInterface.dismiss();
                        Settings.System.putInt(context.getContentResolver(), CS_IMS, 0);
                        imsPref.setChecked(false);
                        if (notificationPref != null) notificationPref.setEnabled(false);
                        if (msActPref != null) msActPref.setEnabled(false);
                        sendBroadcast(preference.getContext(), 0);
                    });
                } else {
                    builder.setTitle(R.string.ims_enable_title);
                    builder.setMessage(R.string.ims_enable_message);
                    builder.setPositiveButton(R.string.ims_enable_button, (dialogInterface, i) -> {
                        dialogInterface.dismiss();
                        Settings.System.putInt(context.getContentResolver(), CS_IMS, 1);
                        imsPref.setChecked(true);
                        if (notificationPref != null) notificationPref.setEnabled(true);
                        if (msActPref != null) msActPref.setEnabled(true);
                        sendBroadcast(preference.getContext(), 0);
                    });
                }
                builder.setNegativeButton(android.R.string.cancel, (dialogInterface, i) -> dialogInterface.dismiss());
                builder.create().show();
                return false;
            });
        }

        SwitchPreferenceCompat modemPref = findPreference(CS_RE_APPLY_MODEM);
        if (modemPref != null) {
            modemPref.setChecked(
                    Settings.System.getInt(context.getContentResolver(), CS_RE_APPLY_MODEM, 0) == 1);
            modemPref.setOnPreferenceChangeListener((preference, newValue) -> {
                boolean enable = (boolean) newValue;
                Settings.System.putInt(context.getContentResolver(), CS_RE_APPLY_MODEM, enable ? 1 : 0);
                modemPref.setChecked(enable);
                sendBroadcast(preference.getContext(), 1);
                return false;
            });
        }
    }

    private static String currentPerfProfile(ListPreference pref) {
        String value = SystemProperties.get(PERF_PROFILE_PROP, PERF_PROFILE_DEFAULT);
        return pref.findIndexOfValue(value) >= 0 ? value : PERF_PROFILE_DEFAULT;
    }

    private static void updatePerfSummary(ListPreference pref, String value) {
        updateListSummary(pref, value);
    }

    private static void updateListSummary(ListPreference pref, String value) {
        int idx = pref.findIndexOfValue(value);
        CharSequence[] entries = pref.getEntries();
        if (idx >= 0 && entries != null && idx < entries.length) {
            pref.setSummary(entries[idx]);
        }
    }

    private static String currentCaptivePortalServer(Context context) {
        int mode = Settings.Global.getInt(context.getContentResolver(),
                Settings.Global.CAPTIVE_PORTAL_MODE,
                Settings.Global.CAPTIVE_PORTAL_MODE_PROMPT);
        if (mode == Settings.Global.CAPTIVE_PORTAL_MODE_IGNORE) {
            return "disabled";
        }
        String httpsUrl = Settings.Global.getString(context.getContentResolver(),
                Settings.Global.CAPTIVE_PORTAL_HTTPS_URL);
        if (httpsUrl == null || httpsUrl.isEmpty()) {
            return "default";
        }
        if (httpsUrl.contains("cp.cloudflare.com")) {
            return "cloudflare";
        }
        if (httpsUrl.contains("connect.rom.miui.com")) {
            return "xiaomi";
        }
        if (httpsUrl.contains("connectivitycheck.platform.hicloud.com")) {
            return "huawei";
        }
        return "default";
    }

    private static void applyCaptivePortalServer(Context context, String server) {
        android.content.ContentResolver resolver = context.getContentResolver();
        switch (server) {
            case "disabled":
                Settings.Global.putInt(resolver, Settings.Global.CAPTIVE_PORTAL_MODE,
                        Settings.Global.CAPTIVE_PORTAL_MODE_IGNORE);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTPS_URL, null);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTP_URL, null);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_FALLBACK_URL, null);
                break;
            case "cloudflare":
                Settings.Global.putInt(resolver, Settings.Global.CAPTIVE_PORTAL_MODE,
                        Settings.Global.CAPTIVE_PORTAL_MODE_PROMPT);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTPS_URL,
                        "https://cp.cloudflare.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTP_URL,
                        "http://cp.cloudflare.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_FALLBACK_URL,
                        "http://cp.cloudflare.com/generate_204");
                break;
            case "xiaomi":
                Settings.Global.putInt(resolver, Settings.Global.CAPTIVE_PORTAL_MODE,
                        Settings.Global.CAPTIVE_PORTAL_MODE_PROMPT);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTPS_URL,
                        "https://connect.rom.miui.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTP_URL,
                        "http://connect.rom.miui.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_FALLBACK_URL,
                        "http://connect.rom.miui.com/generate_204");
                break;
            case "huawei":
                Settings.Global.putInt(resolver, Settings.Global.CAPTIVE_PORTAL_MODE,
                        Settings.Global.CAPTIVE_PORTAL_MODE_PROMPT);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTPS_URL,
                        "https://connectivitycheck.platform.hicloud.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTP_URL,
                        "http://connectivitycheck.platform.hicloud.com/generate_204");
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_FALLBACK_URL,
                        "http://connectivitycheck.platform.hicloud.com/generate_204");
                break;
            case "default":
            default:
                Settings.Global.putInt(resolver, Settings.Global.CAPTIVE_PORTAL_MODE,
                        Settings.Global.CAPTIVE_PORTAL_MODE_PROMPT);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTPS_URL, null);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_HTTP_URL, null);
                Settings.Global.putString(resolver, Settings.Global.CAPTIVE_PORTAL_FALLBACK_URL, null);
                break;
        }
    }

    private void updateNfcSummary(ListPreference pref, String value) {
        if ("auto".equals(value)) {
            String detected = SystemProperties.get(NFC_HW_PROP, "");
            String hwLabel = "felica".equals(detected)
                    ? getString(R.string.nfc_hw_felica)
                    : getString(R.string.nfc_hw_nxp);
            pref.setSummary(getString(R.string.nfc_variant_auto_active, hwLabel));
            return;
        }
        int idx = pref.findIndexOfValue(value);
        CharSequence[] entries = pref.getEntries();
        if (idx >= 0 && entries != null && idx < entries.length) {
            pref.setSummary(entries[idx]);
        }
    }

    private static boolean applyPerfProfile(Context context, String profile) {
        try {
            SystemProperties.set(PERF_PROFILE_PROP, profile);
            return true;
        } catch (RuntimeException e) {
            Toast.makeText(context, R.string.perf_profile_failed, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private static String currentWifiBand(ListPreference pref) {
        String value = SystemProperties.get(WIFI_BAND_PROP, WIFI_BAND_DEFAULT);
        return pref.findIndexOfValue(value) >= 0 ? value : WIFI_BAND_DEFAULT;
    }

    private static boolean applyWifiBand(Context context, String band) {
        try {
            SystemProperties.set(WIFI_BAND_PROP, band);
            return true;
        } catch (RuntimeException e) {
            Toast.makeText(context, R.string.wifi_band_failed, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    static String nfcConfigFileFor(String variant) {
        return "felica".equals(variant) ? NFC_CFG_FELICA : "";
    }

    @Override
    public boolean onPreferenceChange(Preference preference, Object o) {
        Context context = preference.getContext();
        switch (preference.getKey()) {
            case GLOVE_MODE:
                Settings.System.putInt(context.getContentResolver(), GLOVE_MODE, (boolean) o ? 1 : 0);
                SystemProperties.set(GLOVE_PROP, (boolean) o ? "1" : "0");
                return true;
            case SMART_STAMINA_MODE:
                Settings.System.putInt(context.getContentResolver(), SMART_STAMINA_MODE, (boolean) o ? 1 : 0);
                SystemProperties.set(SMART_STAMINA_PROP, (boolean) o ? "1" : "0");
                return true;
            case CS_NOTIFICATION:
                Settings.System.putInt(context.getContentResolver(), CS_NOTIFICATION, (boolean) o ? 1 : 0);
                return true;
            case NS_SERVICE:
                Settings.System.putInt(context.getContentResolver(), NS_SERVICE, (boolean) o ? 1 : 0);
                return true;
            case WIFI_BAND: {
                String band = (String) o;
                ListPreference wifiBandPref = (ListPreference) preference;
                if (wifiBandPref.findIndexOfValue(band) < 0) {
                    return false;
                }
                if (applyWifiBand(context, band)) {
                    updateListSummary(wifiBandPref, band);
                    return true;
                }
                return false;
            }
            case CAPTIVE_PORTAL_SERVER: {
                String server = (String) o;
                ListPreference captivePref = (ListPreference) preference;
                if (captivePref.findIndexOfValue(server) < 0) {
                    return false;
                }
                applyCaptivePortalServer(context, server);
                updateListSummary(captivePref, server);
                return true;
            }
            case NFC_VARIANT: {
                String variant = (String) o;
                ListPreference nfcPref = (ListPreference) preference;
                SystemProperties.set(NFC_VARIANT_PROP, variant);
                if (!"auto".equals(variant)) {
                    SystemProperties.set(NFC_CFG_PROP, nfcConfigFileFor(variant));
                }
                updateNfcSummary(nfcPref, variant);

                AlertDialog.Builder builder = new AlertDialog.Builder(context);
                builder.setTitle(R.string.nfc_reboot_title);
                builder.setMessage(R.string.nfc_reboot_message);
                builder.setPositiveButton(android.R.string.ok, (dialogInterface, i) -> dialogInterface.dismiss());
                builder.create().show();
                return true;
            }
            case PERF_PROFILE: {
                String profile = (String) o;
                ListPreference perfPref = (ListPreference) preference;
                if (perfPref.findIndexOfValue(profile) < 0) {
                    return false;
                }
                if (profile.equals(currentPerfProfile(perfPref))) {
                    updatePerfSummary(perfPref, profile);
                    return true;
                }
                if (!PERF_PROFILE_PERFORMANCE.equals(profile)) {
                    if (applyPerfProfile(context, profile)) {
                        updatePerfSummary(perfPref, profile);
                        return true;
                    }
                    return false;
                }

                AlertDialog.Builder builder = new AlertDialog.Builder(context);
                builder.setTitle(R.string.perf_profile_performance_title);
                builder.setMessage(R.string.perf_profile_performance_warning);
                builder.setPositiveButton(R.string.perf_profile_use_performance, (dialogInterface, i) -> {
                    dialogInterface.dismiss();
                    if (applyPerfProfile(context, profile)) {
                        perfPref.setValue(profile);
                        updatePerfSummary(perfPref, profile);
                    }
                });
                builder.setNegativeButton(android.R.string.cancel, (dialogInterface, i) -> dialogInterface.dismiss());
                builder.create().show();
                return false;
            }
        }
        return false;
    }

    private void sendBroadcast(Context context, int pref) {
        Intent broadcast = new Intent();
        broadcast.putExtra("pref", pref);
        if (pref == 0) {
            broadcast.putExtra(CS_IMS, Settings.System.getInt(context.getContentResolver(), CS_IMS, 1));
        }
        if (pref == 1) {
            broadcast.putExtra(
                    CS_RE_APPLY_MODEM,
                    Settings.System.getInt(context.getContentResolver(), CS_RE_APPLY_MODEM, 0));
        }
        broadcast.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .setComponent(new ComponentName(
                        "com.sonymobile.customizationselector",
                        "com.sonymobile.customizationselector.PreferenceReceiver"));
        context.sendBroadcast(broadcast);
    }
}
