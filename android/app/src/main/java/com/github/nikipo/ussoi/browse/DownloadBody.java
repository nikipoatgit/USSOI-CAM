package com.github.nikipo.ussoi.browse;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import ussoi.v1.DownloadHead;
import ussoi.v1.ErrorCode;

/** What a download sends: one file as it is, or a folder as a ZIP file that is made on the way. */
abstract class DownloadBody implements AutoCloseable {

    private static final int BUFFER = 64 * 1024;

    abstract DownloadHead head();

    /** Any exception means that the download is not complete. */
    abstract void write(OutputStream out) throws IOException;

    @Override
    public void close() throws IOException {
    }

    static DownloadBody of(SharedFiles files, String path) throws IOException {
        File file = files.resolve(path);
        return file.isDirectory() ? new OfFolder(files, file) : new OfFile(files.nameOf(file), file);
    }

    private static final class OfFile extends DownloadBody {
        private final String name;
        private final long size;
        private final InputStream in;

        OfFile(String name, File file) throws IOException {
            if (!file.isFile()) throw new BrowseException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This cannot be downloaded.");
            this.name = name;
            size = file.length();
            try {
                in = new FileInputStream(file);
            } catch (IOException e) {
                throw new BrowseException(ErrorCode.ERROR_CODE_PERMISSION, "Android does not let apps read this file.");
            }
        }

        @Override
        DownloadHead head() {
            return DownloadHead.newBuilder().setName(name).setSizeBytes(size).build();
        }

        @Override
        void write(OutputStream out) throws IOException {
            byte[] buffer = new byte[BUFFER];
            for (long left = size; left > 0; ) {
                int count = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (count < 0) throw new IOException("The file became shorter.");
                out.write(buffer, 0, count);
                left -= count;
            }
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    private static final class OfFolder extends DownloadBody {
        private static final int MAX_MISSING_LINES = 1000;

        private static final class Item {
            final File file;
            final String name;

            Item(File file, String name) {
                this.file = file;
                this.name = name;
            }
        }

        /** Without its own buffer of 512 bytes, which would cut every file into pieces of that size. */
        private static final class PlainZip extends ZipOutputStream {
            PlainZip(OutputStream out) {
                super(out);
                buf = new byte[BUFFER];
                setLevel(Deflater.NO_COMPRESSION);
            }
        }

        private final SharedFiles files;
        private final List<String> basePaths;
        private final File top;
        private final String name;
        private final StringBuilder missing = new StringBuilder();
        private int missingCount;

        OfFolder(SharedFiles files, File top) throws BrowseException {
            if (top.list() == null) {
                throw new BrowseException(ErrorCode.ERROR_CODE_PERMISSION, "Android does not let apps read this folder.");
            }
            this.files = files;
            basePaths = files.basePaths();
            this.top = top;
            name = files.nameOf(top);
        }

        @Override
        DownloadHead head() {
            return DownloadHead.newBuilder().setName(name + ".zip").build();
        }

        @Override
        void write(OutputStream out) throws IOException {
            ZipOutputStream zip = new PlainZip(out);
            byte[] buffer = new byte[BUFFER];
            Deque<Item> open = new ArrayDeque<>();
            open.push(new Item(top, name));
            while (!open.isEmpty()) {
                Item folder = open.pop();
                zip.putNextEntry(entry(folder.file, folder.name + "/"));
                zip.closeEntry();
                String[] children = folder.file.list();
                if (children == null) {
                    leaveOut(folder.name + "/");
                    continue;
                }
                for (String child : children) {
                    Item item = new Item(new File(folder.file, child), folder.name + "/" + child);
                    // A link could lead outside, or round in circles.
                    if (!isPlain(item.file)) leaveOut(item.name);
                    else if (item.file.isDirectory()) open.push(item);
                    else add(zip, item, buffer);
                }
            }
            if (missingCount > 0) {
                if (missingCount > MAX_MISSING_LINES) missing.append("and ").append(missingCount - MAX_MISSING_LINES).append(" more\n");
                zip.putNextEntry(new ZipEntry("not-included.txt"));
                zip.write(missing.toString().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.finish();
        }

        private boolean isPlain(File file) {
            try {
                return file.getCanonicalPath().equals(file.getPath()) && files.isShared(file, basePaths);
            } catch (IOException e) {
                return false;
            }
        }

        private void add(ZipOutputStream zip, Item item, byte[] buffer) throws IOException {
            InputStream in;
            try {
                if (!item.file.isFile()) throw new IOException("Not a file");
                in = new FileInputStream(item.file);
            } catch (IOException e) {
                leaveOut(item.name);
                return;
            }
            try {
                zip.putNextEntry(entry(item.file, item.name));
                for (int count = read(in, buffer, item); count > 0; count = read(in, buffer, item)) zip.write(buffer, 0, count);
                zip.closeEntry();
            } finally {
                in.close();
            }
        }

        /** Only a failed read is forgiven, not a failed write. */
        private int read(InputStream in, byte[] buffer, Item item) {
            try {
                return in.read(buffer);
            } catch (IOException e) {
                leaveOut(item.name + " (only its beginning is included)");
                return -1;
            }
        }

        private static ZipEntry entry(File file, String name) {
            ZipEntry entry = new ZipEntry(name);
            entry.setTime(file.lastModified());
            return entry;
        }

        private void leaveOut(String what) {
            if (++missingCount <= MAX_MISSING_LINES) missing.append(what).append('\n');
        }
    }
}
