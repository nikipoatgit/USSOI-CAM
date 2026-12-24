package com.github.nikipo.ussoi.browse;

import android.content.Context;
import android.os.Environment;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import com.google.protobuf.ByteString;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import ussoi.v1.BrowseResponse;
import ussoi.v1.ErrorCode;
import ussoi.v1.FolderEntry;
import ussoi.v1.FolderListing;

/**
 * The shared storage and SD cards. Everything else, and what belongs to this app, stays closed.
 * {@link #resolve} is the only way from a path of the browser to a file. Keeps no state, so any thread may use it.
 */
final class SharedFiles {

    /** A storage and the name the admin sees. */
    static final class Root {
        final String name;
        final File folder;

        Root(String name, File folder) {
            this.name = name;
            this.folder = folder;
        }
    }

    /** Looks at one file. Tests have their own. */
    interface Stat {
        /**
         * @return folder or not, size and time, without name and path; {@code null} if it cannot be read
         */
        FolderEntry.Builder of(String path);
    }

    /** Asked each time, because a card may come and go. */
    private final Supplier<List<Root>> roots;
    private final String ownFolder;
    private final Stat stat;

    /** The storages of this phone. */
    static SharedFiles of(Context context) {
        String own = "/Android/data/" + context.getPackageName();
        return new SharedFiles(() -> {
            List<Root> found = new ArrayList<>();
            found.add(new Root("Internal storage", Environment.getExternalStorageDirectory()));
            File[] volumes = context.getExternalFilesDirs(null);
            // The first one is on the internal storage. A card that is not ready is null.
            for (int i = 1; i < volumes.length; i++) {
                int end = volumes[i] == null ? -1 : volumes[i].getPath().indexOf("/Android/data/");
                if (end > 0) {
                    found.add(new Root(volumes.length == 2 ? "SD card" : "SD card " + i,
                            new File(volumes[i].getPath().substring(0, end))));
                }
            }
            return found;
        }, own, SharedFiles::statOf);
    }

    /**
     * @param roots     the storages at this moment
     * @param ownFolder of this app, inside a root; starts with a slash
     */
    SharedFiles(Supplier<List<Root>> roots, String ownFolder, Stat stat) {
        this.roots = roots;
        this.ownFolder = ownFolder;
        this.stat = stat;
    }

    private static FolderEntry.Builder statOf(String path) {
        try {
            StructStat found = Os.stat(path);
            boolean folder = OsConstants.S_ISDIR(found.st_mode);
            return FolderEntry.newBuilder().setIsFolder(folder).setSizeBytes(folder ? 0 : found.st_size)
                    .setModifiedAtMs(found.st_mtime * 1000);
        } catch (ErrnoException e) {
            return null;
        }
    }

    /**
     * Finds the real place of what the browser named, after links, if it may be seen.
     *
     * @param path as the browser sent it, not trusted
     * @return a file or folder that exists
     * @throws BrowseException if it is outside of the shared storage, belongs to this app or is gone
     */
    File resolve(String path) throws BrowseException {
        File file;
        try {
            file = new File(path).getCanonicalFile();
        } catch (IOException e) {
            throw gone();
        }
        if (!isShared(file)) {
            throw new BrowseException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, "Only the shared storage of the phone can be opened.");
        }
        if (!file.exists()) throw gone();
        return file;
    }

    private boolean isShared(File file) {
        return isShared(file, basePaths());
    }

    /** The real paths of the storages, to check many files with {@link #isShared(File, List)}. */
    List<String> basePaths() {
        List<String> paths = new ArrayList<>();
        for (Root root : roots.get()) {
            try {
                paths.add(root.folder.getCanonicalPath());
            } catch (IOException e) {
                // A card that was just taken out.
            }
        }
        return paths;
    }

    /**
     * Tells if a file is in one of the storages and not in the folder of this app.
     *
     * @param file      canonical
     * @param basePaths from {@link #basePaths}
     */
    boolean isShared(File file, List<String> basePaths) {
        for (String base : basePaths) {
            // Android's shared storage does not tell upper from lower case.
            if (isIn(file.getPath(), base)) return !isIn(file.getPath().toLowerCase(Locale.ROOT),
                    (base + ownFolder).toLowerCase(Locale.ROOT));
        }
        return false;
    }

    /** True for the folder itself too. */
    private static boolean isIn(String path, String folder) {
        return path.equals(folder) || path.startsWith(folder + "/");
    }

    /**
     * The name for the saved file. A whole storage has the name the admin sees, because the name of its folder means
     * nothing to them.
     *
     * @param file canonical
     */
    String nameOf(File file) {
        for (Root root : roots.get()) {
            try {
                if (root.folder.getCanonicalFile().equals(file)) return root.name;
            } catch (IOException e) {
                // Not this one, then.
            }
        }
        return file.getName();
    }

    /**
     * Sends the content of a folder, in the order Android gives it. Files that cannot be read are left out.
     *
     * @param path  as the browser sent it, empty for the list of storages
     * @param knownFingerprint fingerprint of the list the server has, empty for none
     * @throws BrowseException if it may not be seen, is gone, is no folder or cannot be read
     */
    void list(String path, ByteString knownFingerprint, BrowseSource.Sink sink)
            throws IOException, InterruptedException {
        ChunkedListSender<FolderEntry> sender = new ChunkedListSender<>(sink, knownFingerprint,
                entries -> BrowseResponse.newBuilder().setFolder(FolderListing.newBuilder().addAllEntries(entries)));
        if (path.isEmpty()) {
            for (Root root : roots.get()) add(sender, root.name, root.folder.getPath());
        } else {
            File folder = resolve(path);
            if (!folder.isDirectory()) throw new BrowseException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This is not a folder.");
            String[] names = folder.list();
            if (names == null) {
                throw new BrowseException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, "Android does not let apps read this folder.");
            }
            for (String name : names) {
                if (!sink.isWanted()) return;
                add(sender, name, folder.getPath() + "/" + name);
            }
        }
        sender.finish();
    }

    private void add(ChunkedListSender<FolderEntry> sender, String name, String path)
            throws IOException, InterruptedException {
        FolderEntry.Builder entry = stat.of(path);
        if (entry != null) sender.add(entry.setName(name).setPath(path).build());
    }

    private static BrowseException gone() {
        return new BrowseException(ErrorCode.ERROR_CODE_NOT_FOUND, "This is no longer on the phone.");
    }
}
