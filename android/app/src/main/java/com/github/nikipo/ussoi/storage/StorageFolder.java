package com.github.nikipo.ussoi.storage;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

/** The folder the user chose for recordings and logs. Calls touch the disk: keep them off the control thread. */
public final class StorageFolder {

    /** Read and write, kept over a reboot. */
    private static final int ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    private final Context context;
    private final Settings settings;

    public StorageFolder(Context context, Settings settings) {
        this.context = context.getApplicationContext();
        this.settings = settings;
    }

    /**
     * Keeps the permission for a folder the user has picked, and remembers it.
     *
     * @param tree the result of Android's folder picker
     */
    public void choose(Uri tree) {
        context.getContentResolver().takePersistableUriPermission(tree, ACCESS);
        settings.setFolderUri(tree.toString());
    }

    /** For people. {@code null} if no folder is chosen or it is gone, empty if it has no name. */
    public String name() {
        DocumentFile root = root();
        if (root == null) return null;
        String name = root.getName();
        return name == null ? "" : name;
    }

    /** The folder for recordings, created if needed. {@code null} if no folder is chosen or it is gone. */
    public DocumentFile videos() {
        return subfolder("videos");
    }

    /** The folder for logs, created if needed. {@code null} if no folder is chosen or it is gone. */
    public DocumentFile logs() {
        return subfolder("log");
    }

    private DocumentFile root() {
        String uri = settings.folderUri();
        if (uri.isEmpty()) return null;
        try {
            DocumentFile root = DocumentFile.fromTreeUri(context, Uri.parse(uri));
            return root != null && root.isDirectory() && root.canWrite() ? root : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private DocumentFile subfolder(String name) {
        DocumentFile root = root();
        if (root == null) return null;
        try {
            DocumentFile found = root.findFile(name);
            return found != null ? found : root.createDirectory(name);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
