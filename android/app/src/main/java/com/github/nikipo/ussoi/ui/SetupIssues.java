package com.github.nikipo.ussoi.ui;

import android.content.Context;
import android.os.PowerManager;

import com.github.nikipo.ussoi.service.ServiceRestartReceiver;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;
import com.github.nikipo.ussoi.system.Permissions;

import java.util.Collections;
import java.util.List;

/**
 * Everything that keeps a function from working now. {@link MainActivity} shows how many there are, and
 * {@link SettingsActivity} lists them with a button to fix each. It is a snapshot: ask again when a screen comes back.
 */
final class SetupIssues {

    /** No folder for recordings is chosen, or it cannot be used. */
    final boolean folder;
    /** Android's battery saving may still stop the app in the background. */
    final boolean backgroundUse;
    /** The app may not display over other apps. It needs that to get the camera back after a restart by itself. */
    final boolean overlay;
    /** Empty until Start has asked for them, because Start does that by itself. */
    final List<Permissions.Need> permissions;

    private SetupIssues(boolean folder, boolean backgroundUse, boolean overlay, List<Permissions.Need> permissions) {
        this.folder = folder;
        this.backgroundUse = backgroundUse;
        this.overlay = overlay;
        this.permissions = permissions;
    }

    /** Checks everything as it is at this moment. */
    static SetupIssues of(Context context) {
        Settings settings = Settings.get(context);
        PowerManager power = context.getSystemService(PowerManager.class);
        return new SetupIssues(new StorageFolder(context, settings).name() == null,
                !power.isIgnoringBatteryOptimizations(context.getPackageName()),
                settings.stayConnected() && ServiceRestartReceiver.needsScreen()
                        && !ServiceRestartReceiver.mayShowScreen(context),
                settings.askedPermissions() ? Permissions.missing(context, settings.tunnels())
                        : Collections.emptyList());
    }

    int count() {
        return permissions.size() + (folder ? 1 : 0) + (backgroundUse ? 1 : 0) + (overlay ? 1 : 0);
    }
}
