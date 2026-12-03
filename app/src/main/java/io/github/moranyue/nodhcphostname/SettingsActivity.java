package io.github.moranyue.nodhcphostname;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.Log;
import android.widget.CheckBox;
import android.widget.RadioGroup;
import android.widget.TextView;

import io.github.libxposed.service.XposedService;

/**
 * Settings screen. Reads and writes the module's remote preferences group.
 *
 * <p>The framework gives the hooked process a live preferences view, so a write
 * from here reaches the network stack without restarting it; the next DHCP
 * exchange already uses the new list.
 */
public class SettingsActivity extends Activity {
    private static final String TAG = "NoDhcpHostname";

    private TextView status;
    private RadioGroup profileGroup;
    private CheckBox appendRequired;
    private TextView preview;

    private final Runnable serviceListener = this::onServiceStateChanged;
    private boolean binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setTitle(R.string.settings_title);

        status = findViewById(R.id.status);
        profileGroup = findViewById(R.id.profile_group);
        appendRequired = findViewById(R.id.append_required);
        preview = findViewById(R.id.preview);

        // Initial state mirrors the defaults; the real values arrive with the binder.
        binding = false;
        profileGroup.check(R.id.profile_off);
        appendRequired.setChecked(true);
        updatePreview();
        setControlsEnabled(false);

        ModuleApp.addServiceListener(serviceListener);
        bind();
    }

    @Override
    protected void onDestroy() {
        ModuleApp.removeServiceListener(serviceListener);
        super.onDestroy();
    }

    private void onServiceStateChanged() {
        runOnUiThread(this::bind);
    }

    private void bind() {
        // Suppress writes for the whole population phase, including a rebind
        // that re-checks controls while the previous listeners are still set.
        binding = false;
        XposedService service = ModuleApp.getService();
        if (service == null) {
            status.setText(R.string.status_unavailable);
            setControlsEnabled(false);
            return;
        }
        try {
            SharedPreferences prefs = service.getRemotePreferences(Prefs.GROUP);
            String profile = prefs.getString(Prefs.KEY_PROFILE, Prefs.PROFILE_OFF);
            boolean append = prefs.getBoolean(Prefs.KEY_APPEND_REQUIRED, true);

            // Populate before enabling writes: listeners are attached afterwards,
            // so restoring the saved state can never echo back as a user edit.
            profileGroup.check(idOf(profile));
            appendRequired.setChecked(append);
            profileGroup.setOnCheckedChangeListener((group, checkedId) -> onUserChanged());
            appendRequired.setOnCheckedChangeListener((button, checked) -> onUserChanged());
            binding = true;

            status.setText(getString(R.string.status_service_format,
                    service.getFrameworkName(), service.getFrameworkVersion()));
            setControlsEnabled(true);
            updatePreview();
        } catch (Throwable t) {
            Log.e(TAG, "Failed to read remote preferences", t);
            binding = false;
            status.setText(R.string.status_unavailable);
            setControlsEnabled(false);
        }
    }

    private void onUserChanged() {
        if (!binding) return;
        save();
        updatePreview();
    }

    private void save() {
        XposedService service = ModuleApp.getService();
        if (service == null) return;
        try {
            service.getRemotePreferences(Prefs.GROUP)
                    .edit()
                    .putString(Prefs.KEY_PROFILE, currentProfile())
                    .putBoolean(Prefs.KEY_APPEND_REQUIRED, appendRequired.isChecked())
                    .apply();
        } catch (Throwable t) {
            Log.e(TAG, "Failed to write remote preferences", t);
            status.setText(R.string.status_unavailable);
        }
    }

    private void updatePreview() {
        byte[] table = Prefs.tableFor(currentProfile());
        if (table == null) {
            preview.setText(R.string.preview_off);
            return;
        }
        byte[] effective = appendRequired.isChecked() ? Prefs.withRequiredOptions(table) : table;
        preview.setText(getString(R.string.preview_format,
                Prefs.describe(effective), effective.length));
    }

    private String currentProfile() {
        return profileOf(profileGroup.getCheckedRadioButtonId());
    }

    private static String profileOf(int checkedId) {
        if (checkedId == R.id.profile_linux) return Prefs.PROFILE_LINUX;
        if (checkedId == R.id.profile_apple) return Prefs.PROFILE_APPLE;
        if (checkedId == R.id.profile_windows) return Prefs.PROFILE_WINDOWS;
        return Prefs.PROFILE_OFF;
    }

    private static int idOf(String profile) {
        if (Prefs.PROFILE_LINUX.equals(profile)) return R.id.profile_linux;
        if (Prefs.PROFILE_APPLE.equals(profile)) return R.id.profile_apple;
        if (Prefs.PROFILE_WINDOWS.equals(profile)) return R.id.profile_windows;
        return R.id.profile_off;
    }

    private void setControlsEnabled(boolean enabled) {
        for (int i = 0; i < profileGroup.getChildCount(); i++) {
            profileGroup.getChildAt(i).setEnabled(enabled);
        }
        appendRequired.setEnabled(enabled);
    }
}
