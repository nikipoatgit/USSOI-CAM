package com.github.nikipo.ussoi.storage;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

/** The folder the user chose for recordings and logs. Calls touch the disk: keep them off the control thread. */
public final class StorageFolder {

    /** Read and write, kept over a reboot. */
    private static final int ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    /** One for the whole app, because there are several objects of this class for the same folder. */
    private static final Object CREATE_LOCK = new Object();

    private final Context context;
    private final Settings settings;
    /** The folder of the last recording and its name, or {@code null}. Only with {@link #CREATE_LOCK}. */
    private DocumentFile recording;
    private String recordingName;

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

    /**
     * The folder for the files of one recording, inside the folder {@code videos}. Both are created if needed. Cameras
     * that ask for the same name one after the other, or at the same time, get the same folder.
     *
     * @param name of a recording that is new or the last one asked for. An older folder is not searched for, because
     *     Android asks the storage once for each entry, which takes seconds when there are many
     * @return {@code null} if no folder is chosen or it is gone
     */
    public DocumentFile recording(String name) {
        synchronized (CREATE_LOCK) {
            DocumentFile videos = subfolder("videos");
            if (videos == null) return null;
            try {
                boolean known = name.equals(recordingName) && recording.isDirectory()
                        && videos.getUri().equals(recording.getParentFile().getUri()); // else the user chose another one
                if (known) return recording;
                recording = videos.createDirectory(name);
                recordingName = recording == null ? null : name;
                return recording;
            } catch (RuntimeException e) {
                return null;
            }
        }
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
            // Several recordings start at once, each on its own thread. Android does not refuse a second folder with
            // the same name: it makes "videos (1)".
            synchronized (CREATE_LOCK) {
                DocumentFile found = root.findFile(name);
                return found != null ? found : root.createDirectory(name);
            }
        } catch (RuntimeException e) {
            return null;
        }
    }
}
