package com.sonymobile.customizationselector;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.AlertDialog.Builder;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.widget.AppCompatEditText;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

public class ModemSwitcherActivity extends Activity {

    private static final String TAG = "ModemSwitcher_Debug";

    private static final String INITIAL_MODEM_PREF = "initialModem";

    private String mInitialModem;
    private ListView mModemListView;
    private ModemSwitcher mModemSwitcher;
    private SharedPreferences mPreference;

    private void applyModem(String modem) {
        if (ModemHotApplier.isCallActive(this)) {
            Toast.makeText(this, R.string.modem_hot_apply_call_active, Toast.LENGTH_LONG).show();
            return;
        }
        String fullPath = ModemSwitcher.MODEM_FS_PATH + modem;
        if (mModemSwitcher.applyModemConfiguration(fullPath)) {
            if (!ModemHotApplier.canHotApply(this)) {
                getSystemService(PowerManager.class).reboot(getString(R.string.reboot_reason_modem_debug));
                return;
            }
            AlertDialog progressDialog = new Builder(this, R.style.AppDialog)
                    .setMessage(R.string.modem_hot_applying)
                    .setCancelable(false)
                    .create();
            progressDialog.show();
            ModemHotApplier.applyAsync(this, fullPath, success -> {
                if (!isFinishing() && !isDestroyed() && progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                if (success) {
                    mModemSwitcher.resetConfigurationSet();
                    TextView currentModemView = findViewById(R.id.current_modem);
                    if (currentModemView != null) {
                        currentModemView.setText(modem);
                    }
                    Toast.makeText(this, R.string.modem_hot_applied, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, R.string.modem_hot_apply_failed_reboot, Toast.LENGTH_LONG).show();
                    getSystemService(PowerManager.class).reboot(getString(R.string.reboot_reason_modem_debug));
                }
            });
        } else {
            Toast.makeText(this, R.string.modem_selection_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void saveInitialModem(String str) {
        mInitialModem = mPreference.getString(INITIAL_MODEM_PREF, "");
        CSLog.d(TAG, "Save initial modem" + mInitialModem);

        if (mInitialModem.equals("") && str != null && !str.equals("")) {
            CSLog.d(TAG, "Save initial modem in preference");
            mInitialModem = str;
            mPreference.edit().putString(INITIAL_MODEM_PREF, str).apply();
        }
    }

    private void verifyPick(final String str) {
        Builder builder = new Builder(this, R.style.AppDialog);
        builder.setTitle(R.string.debug_verify_title).setMessage(getResources().getString(R.string.debug_verify_text, str));
        builder.setPositiveButton("OK", (dialogInterface, i) -> applyModem(str));
        builder.setNegativeButton("Cancel", (dialogInterface, i) -> dialogInterface.dismiss());
        builder.create().show();
    }

    public void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        mPreference = (CommonUtil.isDirectBootEnabled() ? createDeviceProtectedStorageContext() : this)
                .getSharedPreferences(Configurator.PREF_PKG, Context.MODE_PRIVATE);

        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        mModemSwitcher = new ModemSwitcher();
        try {
            String currentModem = null;
            try {
                currentModem = ModemSwitcher.getCurrentModemConfig()
                        .replace(ModemSwitcher.MODEM_FS_PATH, "");
            } catch (IOException e) {
                CSLog.w(TAG, "Current modem configuration is unavailable");
            }

            String[] availableModemConfigurations = mModemSwitcher.getAvailableModemConfigurations();
            if (ModemSwitcher.SINGLE_MODEM_FS.equals(currentModem)
                    || (availableModemConfigurations.length == 1
                    && ModemSwitcher.SINGLE_MODEM_FS.equals(availableModemConfigurations[0]))) {
                setContentView(R.layout.modem_handling_single);
                return;
            }
            setContentView(R.layout.modem_handling);
            saveInitialModem(currentModem);

            String unknown = getString(android.R.string.unknownName);
            ((TextView) findViewById(R.id.initial_modem)).setText(
                    mInitialModem.isEmpty() ? unknown : mInitialModem);
            ((TextView) findViewById(R.id.current_modem)).setText(
                    currentModem == null || currentModem.isEmpty() ? unknown : currentModem);
            AppCompatEditText editText = findViewById(R.id.search_modem);

            Button button = findViewById(R.id.restore_button);
            button.setEnabled(Arrays.asList(availableModemConfigurations)
                    .contains(ModemSwitcher.MODEM_FS_PATH + mInitialModem));

            ArrayList<String> modemList = new ArrayList<>();
            for (String m : availableModemConfigurations) {
                modemList.add(m.replace(ModemSwitcher.MODEM_FS_PATH, ""));
            }

            mModemListView = findViewById(R.id.modem_list);
            setupListAdapter(modemList);
            button.setOnClickListener(view -> verifyPick(mInitialModem));

            editText.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence charSequence, int i, int i1, int i2) {
                }

                @Override
                public void onTextChanged(CharSequence charSequence, int i, int i1, int i2) {
                    ArrayList<String> sModems = new ArrayList<>();
                    for (String modemName : modemList) {
                        if (modemName.toLowerCase(Locale.getDefault())
                                .contains(charSequence.toString().toLowerCase(Locale.getDefault()))) {
                            sModems.add(modemName);
                        }
                    }

                    setupListAdapter(sModems);
                }

                @Override
                public void afterTextChanged(Editable editable) {
                }
            });
        } catch (Exception e) {
            CSLog.e(TAG, "Not possible to read the modem files", e);
            finish();
        }
    }

    private synchronized void setupListAdapter(ArrayList<String> modemList) {
        mModemListView.setAdapter(null);
        mModemListView.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, modemList));
        mModemListView.setOnItemClickListener((adapterView, view, i, j) -> {
            Object itemAtPosition = mModemListView.getItemAtPosition(i);
            if (itemAtPosition != null) {
                verifyPick(itemAtPosition.toString());
            }
        });
    }
}
