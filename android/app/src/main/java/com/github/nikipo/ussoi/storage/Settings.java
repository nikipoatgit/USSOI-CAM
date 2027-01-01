package com.github.nikipo.ussoi.storage;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;

import ussoi.v1.TunnelTransport;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.crypto.AEADBadTagException;

/**
 * Everything the app remembers, encrypted. Safe on any thread. There is one object for the process.
 * Reading decrypts the value each time, except for the switches. Changes reach a running session only where it says so.
 */
public final class Settings {

    private static final String FILE = "UsbAppPrefs";
    private static final String SERVER = "ip";
    private static final String SERVER_NAME = "server_name";
    private static final String TYPED_SERVER = "typed_server";
    private static final String ROOM = "roomId";
    private static final String PASSWORD = "roomPwd";
    private static final String PHONE_NAME = "device_name";
    private static final String FOLDER = "LOG_FOLDER_URI";
    private static final String DEVICE_ID = "device_uuid";
    private static final String TUNNELS = "tunnels";
    private static final String OPEN_TUNNELS = "open_tunnels";
    /** Followed by the id of a tunnel. The value is one of the words of {@link #transportName}. */
    private static final String TUNNEL_TRANSPORT = "tunnel_transport_";
    private static final String KEEP_SCREEN_ON = "keep_screen_on";
    private static final String STAY_CONNECTED = "stay_connected";
    private static final String REMOTE_SHELL = "remote_shell";
    private static final String WAS_RUNNING = "was_running";
    private static final String ASKED_PERMISSIONS = "asked_permissions";
    /** The message EventRules in Base64. */
    private static final String EVENT_RULES = "event_rules";
    private static final String BOOT_COUNT = "boot_count";

    /** What an admin may look at. Only files, unless the app was built with personal data. */
    public enum Shared {
        FILES("share_files", true),
        MESSAGES("share_messages", BuildConfig.PERSONAL_DATA),
        CALLS("share_calls", BuildConfig.PERSONAL_DATA),
        NOTIFICATIONS("share_notifications", BuildConfig.PERSONAL_DATA),
        CONTACTS("share_contacts", BuildConfig.PERSONAL_DATA);

        private final String key;
        /** False if this app does not offer it at all. */
        public final boolean exists;

        Shared(String key, boolean exists) {
            this.key = key;
            this.exists = exists;
        }
    }

    /** Pauses between the attempts to open the settings, 2 s in all. */
    private static final long[] RETRY_AFTER_MS = {100, 300, 600, 1_000};

    /** The only one of the process: it is made again only if making it failed. The switches rely on that. */
    private static Settings instance;

    private final SharedPreferences prefs;
    private final CachedBooleanPreference remoteShell;
    private final Map<Shared, CachedBooleanPreference> shared = new EnumMap<>(Shared.class);

    private Settings(SharedPreferences prefs) {
        this.prefs = prefs;
        remoteShell = new CachedBooleanPreference(prefs, REMOTE_SHELL);
        for (Shared what : Shared.values()) shared.put(what, new CachedBooleanPreference(prefs, what.key));
    }

    /** Android's key store did not answer. The settings are still there, so a later call may work. */
    public static final class Unavailable extends IllegalStateException {
        Unavailable(Throwable cause) {
            super("Encrypted settings are not available: " + cause, cause);
        }
    }

    /**
     * Opens the settings at the first call, which can take 2 s if the key store does not answer.
     *
     * @throws Unavailable without losing anything; for everything that runs without the user
     */
    public static synchronized Settings get(Context context) {
        if (instance == null) instance = new Settings(openPatiently(context.getApplicationContext()));
        return instance;
    }

    /** For the screens: if the key store stays broken, the user can only start again with empty settings. */
    public static synchronized Settings getOrReset(Context context) {
        try {
            return get(context);
        } catch (Unavailable e) {
            AppLog.e("settings", "The key store does not work, so the settings start empty", e);
            instance = new Settings(reset(context.getApplicationContext()));
            return instance;
        }
    }

    /** Whether {@link #get} works at the moment. It waits as long as that. */
    public static boolean isAvailable(Context context) {
        try {
            get(context);
            return true;
        } catch (Unavailable e) {
            return false;
        }
    }

    /** The key store sometimes fails for a moment, mostly just after a reboot. That is no reason to delete anything. */
    private static SharedPreferences openPatiently(Context app) {
        for (int attempt = 0; ; attempt++) {
            try {
                return open(app);
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                if (contentsAreLost(e)) {
                    AppLog.e("settings", "The stored settings cannot be decrypted any more, so they start empty", e);
                    return reset(app);
                }
                if (attempt == RETRY_AFTER_MS.length) throw new Unavailable(e);
                SystemClock.sleep(RETRY_AFTER_MS[attempt]);
            }
        }
    }

    /** Whether the key does not match the file, or the file is damaged. */
    static boolean contentsAreLost(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            // The second one is inside the encryption library, under a name of its own.
            if (e instanceof AEADBadTagException
                    || e.getClass().getSimpleName().equals("InvalidProtocolBufferException")) return true;
        }
        return false;
    }

    /** Deletes the settings and their key, then makes empty ones. */
    private static SharedPreferences reset(Context app) {
        try {
            app.deleteSharedPreferences(FILE);
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
            keys.load(null);
            keys.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS);
            return open(app);
        } catch (GeneralSecurityException | IOException e) {
            throw new Unavailable(e);
        }
    }

    private static SharedPreferences open(Context app) throws GeneralSecurityException, IOException {
        MasterKey key = new MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
        return EncryptedSharedPreferences.create(app, FILE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
    }

    /** The server's address as chosen or typed, or empty. */
    public String server() {
        return prefs.getString(SERVER, "");
    }

    /** The name of a server chosen from the list of found ones; empty if the address was typed. */
    public String serverName() {
        return prefs.getString(SERVER_NAME, "");
    }

    /** Takes a server from the list of found ones. The typed address is kept for later. */
    public void chooseDiscoveredServer(String name, String url) {
        prefs.edit().putString(TYPED_SERVER, typedServer()).putString(SERVER_NAME, name).putString(SERVER, url).apply();
    }

    /** What the user typed last, kept while a found server is chosen. */
    public String typedServer() {
        return prefs.getString(TYPED_SERVER, serverName().isEmpty() ? server() : "");
    }

    /** Takes the address the user typed. */
    public void chooseTypedServer(String typed) {
        prefs.edit().putString(TYPED_SERVER, typed).remove(SERVER_NAME).putString(SERVER, typed).apply();
    }

    public String room() {
        return prefs.getString(ROOM, "");
    }

    public void setRoom(String value) {
        put(ROOM, value);
    }

    public String password() {
        return prefs.getString(PASSWORD, "");
    }

    public void setPassword(String value) {
        put(PASSWORD, value);
    }

    /** The name admins and operators see. The phone's model until the user changes it. */
    public String phoneName() {
        return prefs.getString(PHONE_NAME, Build.MODEL);
    }

    public void setPhoneName(String value) {
        put(PHONE_NAME, value);
    }

    /** Whether Start has asked for permissions. Before that a missing one is nothing to worry about. */
    public boolean askedPermissions() {
        return prefs.getBoolean(ASKED_PERMISSIONS, false);
    }

    public void setAskedPermissions() {
        prefs.edit().putBoolean(ASKED_PERMISSIONS, true).apply();
    }

    /** Address of the folder for recordings and logs, or empty. Use it through {@link StorageFolder}. */
    public String folderUri() {
        return prefs.getString(FOLDER, "");
    }

    /** Only for {@link StorageFolder#choose}, which also takes the permission. */
    void setFolderUri(String value) {
        put(FOLDER, value);
    }

    public boolean keepScreenOn() {
        return prefs.getBoolean(KEEP_SCREEN_ON, false);
    }

    public void setKeepScreenOn(boolean on) {
        prefs.edit().putBoolean(KEEP_SCREEN_ON, on).apply();
    }

    /** Whether the app starts again after a reboot, an update or a kill. On by default. */
    public boolean stayConnected() {
        return prefs.getBoolean(STAY_CONNECTED, true);
    }

    public void setStayConnected(boolean on) {
        prefs.edit().putBoolean(STAY_CONNECTED, on).apply();
    }

    /** Off until the user of this phone allows it. Counts at once, also for a running session. */
    public boolean remoteShell() {
        return remoteShell.isOn();
    }

    public void setRemoteShell(boolean on) {
        remoteShell.set(on);
    }

    /** Off until the user of this phone allows it. Counts at once, also for a running session. */
    public boolean isShared(Shared what) {
        return what.exists && shared.get(what).isOn();
    }

    public void setShared(Shared what, boolean on) {
        shared.get(what).set(on);
    }

    /** True from Start until Stop, also while the process is gone. */
    public boolean wasRunning() {
        return prefs.getBoolean(WAS_RUNNING, false);
    }

    public void setWasRunning(boolean running) {
        prefs.edit().putBoolean(WAS_RUNNING, running).apply();
    }

    /**
     * A random id of this installation. Created once, so the server sees the same phone after every restart.
     * Installing the app again gives a new one.
     */
    public synchronized String deviceId() {
        String id = prefs.getString(DEVICE_ID, "");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
            prefs.edit().putString(DEVICE_ID, id).commit();
        }
        return id;
    }

    /** The serial devices the user has set up. Empty if there are none. */
    public List<TunnelConfig> tunnels() {
        return TunnelConfig.listFromJson(prefs.getString(TUNNELS, "[]"));
    }

    public void setTunnels(List<TunnelConfig> tunnels) {
        put(TUNNELS, TunnelConfig.listToJson(tunnels));
    }

    /**
     * Ids of the tunnels the operator opened, so that they open again if Android restarts the process.
     *
     * @return a copy the caller may change
     */
    public Set<String> openTunnels() {
        return new HashSet<>(prefs.getStringSet(OPEN_TUNNELS, new HashSet<>()));
    }

    public void setOpenTunnels(Set<String> ids) {
        prefs.edit().putStringSet(OPEN_TUNNELS, new HashSet<>(ids)).apply();
    }

    /** How the bytes of a tunnel shall travel. Automatic until the operator chose something else. */
    public TunnelTransport tunnelTransport(String tunnelId) {
        String saved = prefs.getString(TUNNEL_TRANSPORT + tunnelId, "");
        for (TunnelTransport transport : TunnelTransport.values()) {
            if (transportName(transport).equals(saved)) return transport;
        }
        return TunnelTransport.TUNNEL_TRANSPORT_AUTO;
    }

    public void setTunnelTransport(String tunnelId, TunnelTransport transport) {
        put(TUNNEL_TRANSPORT + tunnelId, transportName(transport));
    }

    /** Never change these words: phones have them stored. */
    private static String transportName(TunnelTransport transport) {
        switch (transport) {
            case TUNNEL_TRANSPORT_WEBSOCKET:
                return "websocket";
            case TUNNEL_TRANSPORT_UDP:
                return "udp";
            case TUNNEL_TRANSPORT_UDP_TURN:
                return "udp_turn";
            default:
                return "auto";
        }
    }

    /** What this phone watches for, as an {@code EventRules} message. Empty until something was changed. */
    public byte[] eventRules() {
        try {
            return Base64.decode(prefs.getString(EVENT_RULES, ""), Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    public void setEventRules(byte[] rules) {
        put(EVENT_RULES, Base64.encodeToString(rules, Base64.NO_WRAP));
    }

    /** How often Android had started when a session last looked, or -1. */
    public int bootCount() {
        return prefs.getInt(BOOT_COUNT, -1);
    }

    public void setBootCount(int count) {
        prefs.edit().putInt(BOOT_COUNT, count).apply();
    }

    private void put(String key, String value) {
        prefs.edit().putString(key, value).apply();
    }
}
