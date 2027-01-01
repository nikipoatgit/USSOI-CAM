package com.github.nikipo.ussoi.browse;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;

import com.github.nikipo.ussoi.media.Pictures;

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

import ussoi.v1.DownloadHeader;
import ussoi.v1.ErrorCode;

/**
 * What a download sends: one file as it is, or a folder as a ZIP file that is made on the way.
 * Used once by {@link DownloadSession}, on the thread of the download.
 */
abstract class DownloadBody implements AutoCloseable {

    /** In bytes. */
    private static final int BUFFER = 64 * 1024;

    /** Name and size for the browser. The size is missing for a folder, because it is not known before the end. */
    abstract DownloadHeader header();

    /**
     * Writes the whole content. Does not close {@code out}.
     *
     * @throws IOException any exception means that the download is not complete
     */
    abstract void write(OutputStream out) throws IOException;

    @Override
    public void close() throws IOException {
    }

    /**
     * Opens what the browser named. The caller closes the result.
     *
     * @throws BrowseException if it is gone, may not be seen or cannot be read
     */
    static DownloadBody of(SharedFiles files, String path) throws IOException {
        File file = files.resolve(path);
        return file.isDirectory() ? new OfFolder(files, file) : new OfFile(files.nameOf(file), file);
    }

    /** Something that is in memory already. */
    static DownloadBody of(String name, byte[] content) {
        return new DownloadBody() {
            @Override
            DownloadHeader header() {
                return DownloadHeader.newBuilder().setFileName(name).setSizeBytes(content.length).build();
            }

            @Override
            void write(OutputStream out) throws IOException {
                out.write(content);
            }
        };
    }

    /**
     * A picture file as an upright JPEG that is not larger than asked.
     *
     * @param path     as the server sent it, not checked yet
     * @param longSide the most pixels of the longer side
     * @throws BrowseException if it may not be seen or is no picture
     */
    static DownloadBody ofPicture(SharedFiles files, String path, int longSide) throws IOException {
        File file = files.resolve(path);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        options.inSampleSize = 1;
        // A picture of half the size needs a quarter of the memory.
        while (Math.max(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= longSide) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        try {
            Bitmap bitmap = options.outWidth <= 0 ? null : BitmapFactory.decodeFile(file.getPath(), options);
            if (bitmap == null) throw new BrowseException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This is not a picture that Android can read.");
            return of(files.nameOf(file), Pictures.upright(bitmap, turnOf(file), longSide));
        } catch (OutOfMemoryError e) {
            throw new BrowseException(ErrorCode.ERROR_CODE_INTERNAL, "This picture is too large for the phone.");
        }
    }

    /** How a camera wants its picture to be turned, in degrees clockwise. */
    private static int turnOf(File file) {
        try {
            switch (new ExifInterface(file.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (IOException e) {
            return 0; // a kind of file without this
        }
    }

    /** One file. Sends as many bytes as it had when it was opened, because the header has already named that size. */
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
                throw new BrowseException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION,
                        "Android does not let apps read this file.");
            }
        }

        @Override
        DownloadHeader header() {
            return DownloadHeader.newBuilder().setFileName(name).setSizeBytes(size).build();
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

    /**
     * A folder with everything in it. What cannot be read is left out and named in {@code not-included.txt} inside the
     * ZIP file.
     */
    private static final class OfFolder extends DownloadBody {
        /** Names in {@code not-included.txt}. The rest is only counted. */
        private static final int MAX_MISSING_LINES = 1000;

        /** A file or folder and its name inside the ZIP file. */
        private static final class Item {
            final File file;
            final String name;

            Item(File file, String name) {
                this.file = file;
                this.name = name;
            }
        }

        /**
         * Stores without compression, so that the phone has little work.
         * Without its own buffer of 512 bytes, which would cut every file into pieces of that size.
         */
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
        /** Names of what was left out, one on each line. */
        private final StringBuilder missing = new StringBuilder();
        private int missingCount;

        OfFolder(SharedFiles files, File top) throws BrowseException {
            if (top.list() == null) {
                throw new BrowseException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, "Android does not let apps read this folder.");
            }
            this.files = files;
            basePaths = files.basePaths();
            this.top = top;
            name = files.nameOf(top);
        }

        @Override
        DownloadHeader header() {
            return DownloadHeader.newBuilder().setFileName(name + ".zip").build();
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

        /** True if it is no link and may be seen. */
        private boolean isPlain(File file) {
            try {
                return file.getCanonicalPath().equals(file.getPath()) && files.isShared(file, basePaths);
            } catch (IOException e) {
                return false;
            }
        }

        /** Adds one file, or notes it as left out if it cannot be opened. */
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

        /**
         * Reads the next bytes of a file. Only a failed read is forgiven, not a failed write.
         *
         * @return the number of bytes, or -1 at the end and after a failed read
         */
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

        /** Notes a name for {@code not-included.txt}. */
        private void leaveOut(String what) {
            if (++missingCount <= MAX_MISSING_LINES) missing.append(what).append('\n');
        }
    }
}
