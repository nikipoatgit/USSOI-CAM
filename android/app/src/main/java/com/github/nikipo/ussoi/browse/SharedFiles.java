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

import ussoi.v1.BrowseReply;
import ussoi.v1.ErrorCode;
import ussoi.v1.Folder;
import ussoi.v1.FolderEntry;

/** The shared storage and SD cards. Everything else, and what belongs to this app, stays closed. */
final class SharedFiles {

    static final class Root {
        final String name;
        final File folder;

        Root(String name, File folder) {
            this.name = name;
            this.folder = folder;
        }
    }

    /** One look at a file. Null if it cannot be read. */
    interface Stat {
        FolderEntry.Builder of(String path);
    }

    private final Supplier<List<Root>> roots;
    private final String ownFolder;
    private final Stat stat;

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

    /** @param ownFolder of this app, inside a root */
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

    /** The real place of what the browser named, if it may be seen. */
    File resolve(String path) throws BrowseException {
        File file;
        try {
            file = new File(path).getCanonicalFile();
        } catch (IOException e) {
            throw gone();
        }
        if (!isShared(file)) {
            throw new BrowseException(ErrorCode.ERROR_CODE_PERMISSION, "Only the shared storage of the phone can be opened.");
        }
        if (!file.exists()) throw gone();
        return file;
    }

    private boolean isShared(File file) {
        return isShared(file, basePaths());
    }

    /** The real paths of the storages, to check many files with. */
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

    /** @param file canonical */
    boolean isShared(File file, List<String> basePaths) {
        for (String base : basePaths) {
            // Android's shared storage does not tell upper from lower case.
            if (isIn(file.getPath(), base)) return !isIn(file.getPath().toLowerCase(Locale.ROOT),
                    (base + ownFolder).toLowerCase(Locale.ROOT));
        }
        return false;
    }

    private static boolean isIn(String path, String folder) {
        return path.equals(folder) || path.startsWith(folder + "/");
    }

    /** For the saved file. */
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

    void list(String path, ByteString known, BrowseSource.Sink sink) throws IOException, InterruptedException {
        Parts<FolderEntry> parts = new Parts<>(sink, known,
                entries -> BrowseReply.newBuilder().setFolder(Folder.newBuilder().addAllEntries(entries)));
        if (path.isEmpty()) {
            for (Root root : roots.get()) add(parts, root.name, root.folder.getPath());
        } else {
            File folder = resolve(path);
            if (!folder.isDirectory()) throw new BrowseException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This is not a folder.");
            String[] names = folder.list();
            if (names == null) {
                throw new BrowseException(ErrorCode.ERROR_CODE_PERMISSION, "Android does not let apps read this folder.");
            }
            for (String name : names) {
                if (!sink.isWanted()) return;
                add(parts, name, folder.getPath() + "/" + name);
            }
        }
        parts.finish();
    }

    private void add(Parts<FolderEntry> parts, String name, String path) throws IOException, InterruptedException {
        FolderEntry.Builder entry = stat.of(path);
        if (entry != null) parts.add(entry.setName(name).setPath(path).build());
    }

    private static BrowseException gone() {
        return new BrowseException(ErrorCode.ERROR_CODE_NOT_FOUND, "This is no longer on the phone.");
    }
}
