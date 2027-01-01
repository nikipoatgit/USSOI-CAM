package com.github.nikipo.ussoi.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.browse.NotificationHistory;
import com.github.nikipo.ussoi.browse.NotificationListener;
import com.github.nikipo.ussoi.databinding.ActivitySettingsBinding;
import com.github.nikipo.ussoi.databinding.RowActionBinding;
import com.github.nikipo.ussoi.databinding.RowShareBinding;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.VersionChecker;
import com.github.nikipo.ussoi.service.ServiceRestartReceiver;
import com.github.nikipo.ussoi.service.SessionStatus;
import com.github.nikipo.ussoi.service.UssoiService;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;
import com.github.nikipo.ussoi.system.Permissions;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ussoi.v1.TunnelState;

/**
 * What is rarely needed, and what needs attention: the {@link SetupIssues}, the phone's name, the recordings folder,
 * tunnels, and the switches for remote access. {@link MainActivity} opens it. Changes are saved at once. The phone's
 * name and the tunnels are locked while a session runs, because they apply only to the next one.
 */
public final class SettingsActivity extends AppCompatActivity {

    /** Their own setting decides whether an app may start by itself, and no app can read it. */
    private static final List<String> MAKERS_WITH_AUTO_LAUNCH = Arrays.asList("realme", "oppo", "oneplus", "xiaomi",
            "vivo", "huawei", "honor", "tecno", "infinix", "itel");

    private ActivitySettingsBinding view;
    private Settings settings;
    private StorageFolder folder;
    /** The rows of what can be shared. Kinds that this build leaves out have no row. */
    private final Map<Settings.Shared, RowShareBinding> shares = new EnumMap<>(Settings.Shared.class);
    /** Whether a session runs, from the last {@link SessionStatus}. */
    private boolean running;

    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), this::onPermissionsAnswered);
    private final ActivityResultLauncher<Uri> folderPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), this::onFolderPicked);

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        EdgeToEdge.enable(this);
        view = ActivitySettingsBinding.inflate(getLayoutInflater());
        setContentView(view.getRoot());
        ScreenUtils.keepClearOfSystemBars(view.getRoot());
        settings = Settings.getOrReset(this);
        folder = new StorageFolder(this, settings);

        view.back.setOnClickListener(v -> finish());
        ScreenUtils.bind(view.phoneName, settings.phoneName(), settings::setPhoneName);
        view.folder.action.setText(R.string.change);
        view.folder.detail.setVisibility(View.GONE);
        view.folder.action.setOnClickListener(v -> folderPicker.launch(null));
        view.addUsb.setOnClickListener(v -> new UsbTunnelDialog().show(getSupportFragmentManager(), UsbTunnelDialog.TAG));
        view.addBluetooth.setOnClickListener(v -> addBluetooth());
        view.stayConnected.setSaveEnabled(false);
        view.stayConnected.setChecked(settings.stayConnected());
        view.stayConnected.setOnCheckedChangeListener((button, on) -> {
            settings.setStayConnected(on);
            if (ServiceRestartReceiver.isWanted(this)) ServiceRestartReceiver.watch(this);
            showNeeds();
        });
        view.remoteShell.setSaveEnabled(false);
        view.remoteShell.setChecked(settings.remoteShell());
        view.remoteShell.setOnCheckedChangeListener((button, on) -> {
            settings.setRemoteShell(on);
            showShellFiles();
        });
        view.shellFiles.title.setText(R.string.all_files);
        view.shellFiles.detail.setText(R.string.all_files_why);
        view.shellFiles.action.setText(R.string.allow);
        view.shellFiles.action.setContentDescription(getString(R.string.allow) + ", " + getString(R.string.all_files));
        view.shellFiles.action.setOnClickListener(v -> askForAllFiles());
        addShare(Settings.Shared.FILES, R.string.share_files, R.string.all_files, R.string.share_files_why, this::askForAllFiles);
        addShare(Settings.Shared.MESSAGES, R.string.share_messages, R.string.share_messages_need, R.string.share_messages_why,
                () -> permissions.launch(new String[]{Manifest.permission.READ_SMS}));
        addShare(Settings.Shared.CALLS, R.string.share_calls, R.string.share_calls_need, R.string.share_calls_why,
                () -> permissions.launch(new String[]{Manifest.permission.READ_CALL_LOG}));
        addShare(Settings.Shared.NOTIFICATIONS, R.string.share_notifications, R.string.share_notifications_need,
                R.string.share_notifications_why, this::askForNotificationAccess);
        addShare(Settings.Shared.CONTACTS, R.string.share_contacts, R.string.share_contacts_need, R.string.share_contacts_why,
                () -> permissions.launch(new String[]{Manifest.permission.READ_CONTACTS}));
        view.restricted.title.setText(R.string.restricted);
        view.restricted.detail.setText(R.string.restricted_why);
        view.restricted.action.setText(R.string.open);
        view.restricted.action.setContentDescription(getString(R.string.open) + ", " + getString(R.string.restricted));
        view.restricted.action.setOnClickListener(v -> openAppDetails());
        view.autoLaunch.title.setText(R.string.auto_launch);
        view.autoLaunch.detail.setText(R.string.auto_launch_why);
        view.autoLaunch.action.setText(R.string.open);
        view.autoLaunch.action.setOnClickListener(v -> openAutoLaunch());
        view.keepScreenOn.setSaveEnabled(false);
        view.keepScreenOn.setChecked(settings.keepScreenOn());
        view.keepScreenOn.setOnCheckedChangeListener((button, on) -> {
            settings.setKeepScreenOn(on);
            ScreenUtils.keepScreenOn(this, on);
        });
        ScreenUtils.keepScreenOn(this, settings.keepScreenOn());
        view.version.setText(getString(R.string.version, BuildConfig.VERSION_NAME));
        VersionChecker.check(BuildConfig.VERSION_NAME, newer -> runOnUiThread(() ->
                view.version.setText(getString(R.string.version_update, BuildConfig.VERSION_NAME, newer))));
        SessionStatus.current().observe(this, this::showStatus);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showNeeds();
        showShellFiles();
        showShares();
        // A permission may just have been granted, and only a visible app may add it to a running service.
        if (running) UssoiService.refresh(this);
    }

    /** Locks what must not change while a session runs. */
    private void showStatus(SessionStatus status) {
        running = status.isRunning();
        view.lockedHint.setVisibility(running ? View.VISIBLE : View.GONE);
        for (View control : Arrays.asList(view.phoneName, view.addUsb, view.addBluetooth)) {
            control.setEnabled(!running);
        }
        showTunnels();
    }

    /** Draws the list of the selected tunnels again. */
    private void showTunnels() {
        List<TunnelConfig> tunnels = settings.tunnels();
        view.tunnels.removeAllViews();
        view.noTunnels.setVisibility(tunnels.isEmpty() ? View.VISIBLE : View.GONE);
        for (TunnelConfig tunnel : tunnels) {
            String detail = tunnel.kind == TunnelState.Kind.KIND_USB
                    ? getString(R.string.usb_detail, tunnel.baudRate)
                    : getString(R.string.bluetooth_detail, tunnel.address);
            RowActionBinding row = RowActionBinding.inflate(getLayoutInflater(), view.tunnels, true);
            row.title.setText(tunnel.name);
            row.detail.setText(detail);
            row.action.setText(R.string.remove);
            row.action.setEnabled(!running);
            row.action.setOnClickListener(v -> remove(tunnel.id));
        }
    }

    /** Saves a new tunnel and shows it. Called by the two dialogs. */
    void addTunnel(TunnelConfig tunnel) {
        List<TunnelConfig> tunnels = settings.tunnels();
        tunnels.add(tunnel);
        settings.setTunnels(tunnels);
        showTunnels();
    }

    private void remove(String tunnelId) {
        List<TunnelConfig> kept = new ArrayList<>();
        for (TunnelConfig tunnel : settings.tunnels()) if (!tunnel.id.equals(tunnelId)) kept.add(tunnel);
        settings.setTunnels(kept);
        showTunnels();
        showNeeds();
    }

    /** Opens the Bluetooth dialog. From Android 12 on it first asks for the permission; the user then presses again. */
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
        SetupIssues issues = SetupIssues.of(this);
        view.needs.removeAllViews();
        if (issues.folder) {
            addIssue(R.string.recordings_folder, R.string.need_folder_why, R.string.choose,
                    () -> folderPicker.launch(null));
        }
        for (Permissions.Need need : issues.permissions) {
            addIssue(need.title, need.reason, R.string.allow, () -> permissions.launch(need.names));
        }
        if (issues.backgroundUse) {
            addIssue(R.string.need_battery, R.string.need_battery_why, R.string.allow, this::askForBackgroundUse);
        }
        if (issues.overlay) {
            addIssue(R.string.need_overlay, R.string.need_overlay_why, R.string.allow, () -> startActivity(
                    new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri())));
        }
        view.autoLaunch.getRoot().setVisibility(settings.stayConnected() && MAKERS_WITH_AUTO_LAUNCH.contains(
                Build.MANUFACTURER.toLowerCase(Locale.ROOT)) ? View.VISIBLE : View.GONE);
        view.needsHeading.setVisibility(issues.count() == 0 ? View.GONE : View.VISIBLE);
        int folderShown = issues.folder ? View.GONE : View.VISIBLE;
        view.folderHeading.setVisibility(folderShown);
        view.folder.getRoot().setVisibility(folderShown);
        view.folder.title.setText(folder.name());
    }

    /**
     * Adds one row.
     *
     * @param title  string resource, like {@code reason} and {@code action}
     * @param action the word on the button
     * @param fix    runs when the button is pressed
     */
    private void addIssue(int title, int reason, int action, Runnable fix) {
        RowActionBinding row = RowActionBinding.inflate(getLayoutInflater(), view.needs, true);
        row.title.setText(title);
        row.detail.setText(reason);
        row.action.setText(action);
        // TalkBack reads the button alone, and there are several with the same word.
        row.action.setContentDescription(getString(action) + ", " + getString(title));
        row.action.setOnClickListener(v -> fix.run());
    }

    /** Asks Android to leave the app out of its battery saving. */
    // Remote access has to survive a dark screen for hours, which is what this setting is for.
    @SuppressLint("BatteryLife")
    private void askForBackgroundUse() {
        startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()));
    }

    /** Shows the new state. If Android will not ask again, it offers the way to the app's settings. */
    private void onPermissionsAnswered(Map<String, Boolean> answers) {
        showNeeds();
        showShellFiles();
        showShares();
        for (Map.Entry<String, Boolean> answer : answers.entrySet()) {
            if (!answer.getValue() && !shouldShowRequestPermissionRationale(answer.getKey())) {
                Snackbar.make(view.getRoot(), R.string.permission_in_settings, Snackbar.LENGTH_LONG)
                        .setAction(R.string.open_settings, v -> openAppDetails())
                        .show();
                return;
            }
        }
    }

    /** @param tree the chosen folder, or null if the user went back */
    private void onFolderPicked(@Nullable Uri tree) {
        if (tree == null) return;
        folder.choose(tree);
        AppLog.onFolderChanged();
        showNeeds();
    }

    /** Shows the row about access to all files, if the remote shell is allowed but that access is missing. */
    private void showShellFiles() {
        view.shellFiles.getRoot().setVisibility(
                settings.remoteShell() && !Permissions.hasAllFiles(this) ? View.VISIBLE : View.GONE);
    }

    /**
     * Adds a switch, and below it what Android still has to allow. Does nothing for a kind that this build leaves out.
     *
     * @param name string resource of the switch
     * @param need string resource that names the missing access
     * @param why  string resource that says what the access is for
     * @param ask  asks for the access, or opens the screen of Android for it
     */
    private void addShare(Settings.Shared what, int name, int need, int why, Runnable ask) {
        if (!what.exists) return;
        RowShareBinding row = RowShareBinding.inflate(getLayoutInflater(), view.shares, true);
        shares.put(what, row);
        row.allow.setSaveEnabled(false);
        row.allow.setText(name);
        row.allow.setChecked(settings.isShared(what));
        row.allow.setOnCheckedChangeListener((button, on) -> {
            settings.setShared(what, on);
            if (what == Settings.Shared.NOTIFICATIONS) {
                if (on) NotificationListener.turnedOn(this);
                else NotificationHistory.of(this).clear();
            }
            showShares();
            // The other two open a screen of Android, which should not come as a surprise.
            boolean isQuestion = what == Settings.Shared.MESSAGES || what == Settings.Shared.CALLS
                    || what == Settings.Shared.CONTACTS;
            if (on && isQuestion && !Permissions.has(this, what)) ask.run();
        });
        row.need.title.setText(need);
        row.need.detail.setText(why);
        row.need.action.setText(R.string.allow);
        row.need.action.setContentDescription(getString(R.string.allow) + ", " + getString(need));
        row.need.action.setOnClickListener(v -> ask.run());
    }

    /** Shows below each switch whether Android still blocks it. */
    private void showShares() {
        for (Map.Entry<Settings.Shared, RowShareBinding> share : shares.entrySet()) {
            share.getValue().need.getRoot().setVisibility(isMissing(share.getKey()) ? View.VISIBLE : View.GONE);
        }
        // From Android 13 on, apps that do not come from a store need this first.
        boolean mayBeRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && (isMissing(Settings.Shared.MESSAGES) || isMissing(Settings.Shared.CALLS)
                || isMissing(Settings.Shared.NOTIFICATIONS));
        view.restricted.getRoot().setVisibility(mayBeRestricted ? View.VISIBLE : View.GONE);
    }

    /** Whether the user shares this, but Android does not allow it yet. */
    private boolean isMissing(Settings.Shared what) {
        return settings.isShared(what) && !Permissions.has(this, what);
    }

    /** Opens Android's list of apps that may read notifications, or the app's details if there is no such list. */
    private void askForNotificationAccess() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (ActivityNotFoundException e) {
            openAppDetails();
        }
    }

    /** Asks for access to all files. Before Android 11 this is a normal permission, later a screen of Android. */
    private void askForAllFiles() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            permissions.launch(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE});
            return;
        }
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri()));
        } catch (ActivityNotFoundException e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (ActivityNotFoundException none) {
                openAppDetails();
            }
        }
    }

    /** TECNO, Infinix and itel have one list for all apps; elsewhere it is somewhere in the app's own details. */
    private void openAutoLaunch() {
        try {
            startActivity(new Intent().setClassName("com.transsion.phonemaster",
                    "com.cyin.himgr.autostart.AutoStartActivity"));
        } catch (ActivityNotFoundException | SecurityException e) {
            openAppDetails();
        }
    }

    private void openAppDetails() {
        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()));
    }

    private Uri packageUri() {
        return Uri.parse("package:" + getPackageName());
    }
}
