package com.github.nikipo.ussoi.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.control.ConnectionFsm.State;
import com.github.nikipo.ussoi.control.SessionConfig;
import com.github.nikipo.ussoi.databinding.ActivityMainBinding;
import com.github.nikipo.ussoi.databinding.RowActionBinding;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.VersionChecker;
import com.github.nikipo.ussoi.service.SessionStatus;
import com.github.nikipo.ussoi.service.UssoiService;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;
import com.github.nikipo.ussoi.system.Permissions;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import ussoi.v1.TunnelState;

/** The only screen: settings, what is missing, and start and stop. */
public final class MainActivity extends AppCompatActivity {

    private static final String START_AFTER_PERMISSIONS = "startAfterPermissions";

    private ActivityMainBinding view;
    private Settings settings;
    private StorageFolder folder;
    private boolean running;
    private boolean startAfterPermissions;

    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissionsAnswered);
    private final ActivityResultLauncher<Uri> folderPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), this::onFolderPicked);

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        EdgeToEdge.enable(this);
        view = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(view.getRoot());
        keepClearOfSystemBars();
        settings = Settings.get(this);
        folder = new StorageFolder(this, settings);
        startAfterPermissions = state != null && state.getBoolean(START_AFTER_PERMISSIONS);

        bind(view.server, settings.server(), settings::setServer);
        bind(view.room, settings.room(), settings::setRoom);
        bind(view.password, settings.password(), settings::setPassword);
        bind(view.phoneName, settings.phoneName(), settings::setPhoneName);
        view.addUsb.setOnClickListener(v -> new UsbTunnelDialog().show(getSupportFragmentManager(), UsbTunnelDialog.TAG));
        view.addBluetooth.setOnClickListener(v -> addBluetooth());
        view.startStop.setOnClickListener(v -> onStartStop());
        view.keepScreenOn.setChecked(settings.keepScreenOn());
        view.keepScreenOn.setOnCheckedChangeListener((button, on) -> {
            settings.setKeepScreenOn(on);
            applyKeepScreenOn(on);
        });
        applyKeepScreenOn(settings.keepScreenOn());
        view.version.setText(getString(R.string.version, BuildConfig.VERSION_NAME));

        SessionStatus.current().observe(this, this::showStatus);
        VersionChecker.check(BuildConfig.VERSION_NAME, newer -> runOnUiThread(() ->
                view.version.setText(getString(R.string.version_update, BuildConfig.VERSION_NAME, newer))));
    }

    @Override
    protected void onResume() {
        super.onResume();
        showNeeds();
        // Only a visible app may add the camera, microphone and location to a running service.
        if (running) UssoiService.refresh(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(START_AFTER_PERMISSIONS, startAfterPermissions);
    }

    private void showStatus(SessionStatus status) {
        running = status.isRunning();
        view.state.setText(StateText.of(status.state));
        view.state.setTextColor(MaterialColors.getColor(view.state, colorOf(status)));
        view.problem.setText(status.problem);
        view.problem.setVisibility(status.problem.isEmpty() ? View.GONE : View.VISIBLE);
        view.startStop.setText(running ? R.string.stop : R.string.start);
        view.startStop.setEnabled(status.state != State.STOPPING);
        view.lockedHint.setVisibility(running ? View.VISIBLE : View.GONE);
        for (View field : Arrays.asList(view.server, view.room, view.password, view.phoneName, view.addUsb,
                view.addBluetooth)) {
            field.setEnabled(!running);
        }
        showTunnels();
    }

    private static int colorOf(SessionStatus status) {
        if (status.state == State.ONLINE) return androidx.appcompat.R.attr.colorPrimary;
        if (!status.problem.isEmpty()) return androidx.appcompat.R.attr.colorError;
        return com.google.android.material.R.attr.colorOnSurface;
    }

    void showTunnels() {
        List<TunnelConfig> tunnels = settings.tunnels();
        view.tunnels.removeAllViews();
        view.noTunnels.setVisibility(tunnels.isEmpty() ? View.VISIBLE : View.GONE);
        for (TunnelConfig tunnel : tunnels) {
            String detail = tunnel.kind == TunnelState.Kind.KIND_USB
                    ? getString(R.string.usb_detail, tunnel.id, tunnel.baudRate)
                    : getString(R.string.bluetooth_detail, tunnel.address);
            RowActionBinding row = RowActionBinding.inflate(getLayoutInflater(), view.tunnels, true);
            row.title.setText(tunnel.name);
            row.detail.setText(detail);
            row.action.setText(R.string.remove);
            row.action.setEnabled(!running);
            row.action.setOnClickListener(v -> remove(tunnel.id));
        }
    }

    private void remove(String tunnelId) {
        List<TunnelConfig> kept = new ArrayList<>();
        for (TunnelConfig tunnel : settings.tunnels()) if (!tunnel.id.equals(tunnelId)) kept.add(tunnel);
        settings.setTunnels(kept);
        showTunnels();
    }

    private void addBluetooth() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && !Permissions.has(this, Manifest.permission.BLUETOOTH_CONNECT)) {
            permissions.launch(new String[]{Manifest.permission.BLUETOOTH_CONNECT});
            return;
        }
        new BluetoothTunnelDialog().show(getSupportFragmentManager(), BluetoothTunnelDialog.TAG);
    }

    /** Lists everything that is missing, with what it is for and a button to fix it. */
    private void showNeeds() {
        view.needs.removeAllViews();
        if (!folder.isUsable()) {
            addNeed(R.string.need_folder, R.string.need_folder_why, R.string.choose, () -> folderPicker.launch(null));
        }
        for (Permissions.Need need : Permissions.missing(this)) {
            addNeed(need.title, need.reason, R.string.allow, () -> permissions.launch(need.names));
        }
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (!power.isIgnoringBatteryOptimizations(getPackageName())) {
            addNeed(R.string.need_battery, R.string.need_battery_why, R.string.allow, this::askForBackgroundUse);
        }
        view.needsCard.setVisibility(view.needs.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    private void addNeed(int title, int reason, int action, Runnable fix) {
        RowActionBinding row = RowActionBinding.inflate(getLayoutInflater(), view.needs, true);
        row.title.setText(title);
        row.detail.setText(reason);
        row.action.setText(action);
        row.action.setOnClickListener(v -> fix.run());
    }

    // A drone link has to survive a dark screen for a whole flight, which is what this setting is for.
    @SuppressLint("BatteryLife")
    private void askForBackgroundUse() {
        startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()));
    }

    private void onStartStop() {
        if (running) {
            UssoiService.stop(this);
            return;
        }
        String problem = SessionConfig.problem(settings);
        if (problem != null) {
            Snackbar.make(view.getRoot(), problem, Snackbar.LENGTH_LONG).setAnchorView(view.startStop).show();
            return;
        }
        List<String> names = new ArrayList<>();
        for (Permissions.Need need : Permissions.missing(this)) names.addAll(Arrays.asList(need.names));
        if (names.isEmpty()) {
            UssoiService.start(this);
        } else {
            startAfterPermissions = true;
            permissions.launch(names.toArray(new String[0]));
        }
    }

    private void onPermissionsAnswered(Map<String, Boolean> answers) {
        showNeeds();
        if (startAfterPermissions) {
            // What was refused only disables its own feature, and the list on screen says so.
            startAfterPermissions = false;
            UssoiService.start(this);
            return;
        }
        for (Map.Entry<String, Boolean> answer : answers.entrySet()) {
            if (!answer.getValue() && !shouldShowRequestPermissionRationale(answer.getKey())) {
                Snackbar.make(view.getRoot(), R.string.permission_in_settings, Snackbar.LENGTH_LONG)
                        .setAnchorView(view.startStop)
                        .setAction(R.string.open_settings, v -> startActivity(new Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())))
                        .show();
                return;
            }
        }
    }

    private void onFolderPicked(@Nullable Uri tree) {
        if (tree == null) return;
        folder.choose(tree);
        AppLog.onFolderChanged();
        showNeeds();
    }

    private Uri packageUri() {
        return Uri.parse("package:" + getPackageName());
    }

    private void applyKeepScreenOn(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void explainAddress(String typed) {
        ServerAddress address = ServerAddress.parse(typed);
        view.serverLayout.setError(address != null && !address.isEncrypted()
                ? getString(R.string.not_encrypted) : null);
        view.serverLayout.setHelperText(address == null
                ? getString(R.string.server_help) : getString(R.string.server_target, address.toString()));
    }

    private void bind(EditText field, String value, Consumer<String> save) {
        field.addTextChangedListener(new TextWatcher() {
            private String saved = value;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                String now = text.toString();
                if (field == view.server) explainAddress(now);
                if (now.equals(saved)) return;
                saved = now;
                save.accept(now);
            }
        });
        field.setText(value);
    }

    private void keepClearOfSystemBars() {
        ViewCompat.setOnApplyWindowInsetsListener(view.getRoot(), (root, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }
}
