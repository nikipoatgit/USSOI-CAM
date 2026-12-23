package com.github.nikipo.ussoi.ui;

import android.content.Context;
import android.os.PowerManager;

import com.github.nikipo.ussoi.service.StayConnected;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;
import com.github.nikipo.ussoi.system.Permissions;

import java.util.Collections;
import java.util.List;

/** Everything that keeps a function from working now. */
final class Needs {

    final boolean folder;
    final boolean backgroundUse;
    /** To get the camera back after a restart by itself. */
    final boolean overlay;
    /** Empty until Start has asked for them, because Start does that by itself. */
    final List<Permissions.Need> permissions;

    private Needs(boolean folder, boolean backgroundUse, boolean overlay, List<Permissions.Need> permissions) {
        this.folder = folder;
        this.backgroundUse = backgroundUse;
        this.overlay = overlay;
        this.permissions = permissions;
    }

    static Needs of(Context context) {
        Settings settings = Settings.get(context);
        PowerManager power = context.getSystemService(PowerManager.class);
        return new Needs(new StorageFolder(context, settings).name() == null,
                !power.isIgnoringBatteryOptimizations(context.getPackageName()),
                settings.stayConnected() && StayConnected.needsScreen() && !StayConnected.mayShowScreen(context),
                settings.askedPermissions() ? Permissions.missing(context, settings.tunnels())
                        : Collections.emptyList());
    }

    int count() {
        return permissions.size() + (folder ? 1 : 0) + (backgroundUse ? 1 : 0) + (overlay ? 1 : 0);
    }
}
