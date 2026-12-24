package com.github.nikipo.ussoi.logging;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Log files in the app's own storage, used while no folder is chosen or the chosen one fails. */
final class FileLogStore implements LogStore {

    private final File folder;

    FileLogStore(File folder) {
        this.folder = folder;
    }

    @Override
    public List<String> names() throws IOException {
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create " + folder);
        List<String> names = new ArrayList<>();
        String[] all = folder.list();
        if (all != null) {
            for (String name : all) if (RotatingLog.isLogName(name)) names.add(name);
        }
        Collections.sort(names);
        return names;
    }

    @Override
    public long size(String name) {
        return new File(folder, name).length();
    }

    @Override
    public OutputStream append(String name) throws IOException {
        return new FileOutputStream(new File(folder, name), true);
    }

    @Override
    public void delete(String name) throws IOException {
        if (!new File(folder, name).delete()) throw new IOException("Cannot delete " + name);
    }
}
