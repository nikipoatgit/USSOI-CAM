package com.github.nikipo.ussoi.logging;

import android.content.Context;

import androidx.documentfile.provider.DocumentFile;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The log folder inside the folder the user chose.
 * Android gives access to it only through a document provider, so every call is slow.
 */
final class SafLogStore implements LogStore {

    private final Context context;
    private final DocumentFile folder;

    SafLogStore(Context context, DocumentFile folder) {
        this.context = context;
        this.folder = folder;
    }

    @Override
    public List<String> names() {
        List<String> names = new ArrayList<>();
        for (DocumentFile file : folder.listFiles()) {
            String name = file.getName(); // asks the document provider each time
            if (RotatingLog.isLogName(name)) names.add(name);
        }
        Collections.sort(names);
        return names;
    }

    @Override
    public long size(String name) throws IOException {
        return find(name).length();
    }

    @Override
    public OutputStream append(String name) throws IOException {
        DocumentFile file = folder.findFile(name);
        // A generic type keeps the provider from adding a second extension.
        if (file == null) file = folder.createFile("application/octet-stream", name);
        if (file == null) throw new IOException("Cannot create " + name);
        OutputStream out = context.getContentResolver().openOutputStream(file.getUri(), "wa");
        if (out == null) throw new IOException("Cannot open " + name);
        return out;
    }

    @Override
    public void delete(String name) throws IOException {
        if (!find(name).delete()) throw new IOException("Cannot delete " + name);
    }

    private DocumentFile find(String name) throws IOException {
        DocumentFile file = folder.findFile(name);
        if (file == null) throw new IOException(name + " is gone");
        return file;
    }
}
