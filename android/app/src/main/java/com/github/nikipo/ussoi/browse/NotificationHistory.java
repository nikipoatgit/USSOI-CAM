package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.logging.AppLog;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import ussoi.v1.Notification;

/**
 * The latest notifications since the user allowed them, in a file of this app. All state belongs to one thread; the
 * public methods may be called from any.
 */
public final class NotificationHistory {

    /** The server saves them when an admin looks, so this has to last until then. */
    static final int MAX = 2_000;
    /** writeUTF takes at most 65535 bytes, and a character needs up to 3. */
    private static final int MAX_CHARS = 5_000;
    private static final long SAVE_AFTER_MS = 30_000;

    /** A notification as Android shows it. */
    static final class Posted {
        final String key;
        final String app;
        final String title;
        final String text;
        final long atMs;

        Posted(String key, String app, String title, String text, long atMs) {
            this.key = key;
            this.app = app;
            this.title = cut(title);
            this.text = cut(text);
            this.atMs = atMs;
        }

        private static String cut(String text) {
            return text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS);
        }
    }

    private static final class Entry {
        final String key;
        Notification shown;

        Entry(String key, Notification shown) {
            this.key = key;
            this.shown = shown;
        }
    }

    private static NotificationHistory instance;

    private final File file;
    private final long saveAfterMs;
    private final ScheduledExecutorService thread =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "notifications"));
    /** Oldest first. */
    private final Deque<Entry> entries = new ArrayDeque<>();
    /** Those of {@link #entries} that Android still shows, by key; at most one for each. Oldest first. */
    private final Map<String, Entry> showing = new LinkedHashMap<>();
    private final Set<Consumer<Notification>> listeners = new HashSet<>();
    private long lastId;
    private boolean saving;

    public static synchronized NotificationHistory of(Context context) {
        if (instance == null) {
            instance = new NotificationHistory(new File(context.getFilesDir(), "notifications"), SAVE_AFTER_MS);
        }
        return instance;
    }

    NotificationHistory(File file, long saveAfterMs) {
        this.file = file;
        this.saveAfterMs = saveAfterMs;
        thread.execute(this::load);
    }

    void posted(Posted posted) {
        thread.execute(() -> add(posted));
    }

    void removed(String key) {
        thread.execute(() -> {
            Entry entry = showing.get(key);
            if (entry != null) hide(entry);
        });
    }

    /** Everything Android shows now, after this app could not listen for a while. */
    void showing(List<Posted> all) {
        List<Posted> sorted = new ArrayList<>(all);
        sorted.sort((a, b) -> Long.compare(a.atMs, b.atMs));
        thread.execute(() -> {
            Set<String> keys = new HashSet<>();
            for (Posted posted : sorted) keys.add(posted.key);
            for (Entry entry : new ArrayList<>(showing.values())) if (!keys.contains(entry.key)) hide(entry);
            for (Posted posted : sorted) add(posted);
        });
    }

    /** The user does not allow it any more. */
    public void clear() {
        thread.execute(() -> {
            entries.clear();
            showing.clear();
            if (file.exists() && !file.delete()) AppLog.w("notifications", "The history could not be deleted");
        });
    }

    /** Newest first. Later ones go to {@code later}, on the thread of the history. */
    List<Notification> listen(Consumer<Notification> later) throws InterruptedException {
        try {
            return thread.submit(() -> {
                listeners.add(later);
                List<Notification> all = new ArrayList<>();
                entries.descendingIterator().forEachRemaining(entry -> all.add(entry.shown));
                return all;
            }).get();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    void forget(Consumer<Notification> later) {
        thread.execute(() -> listeners.remove(later));
    }

    private void add(Posted posted) {
        Entry old = showing.get(posted.key);
        if (old != null) {
            // Apps post the same again and again. A new text is a new entry, so that the old one can still be read.
            if (old.shown.getTitle().equals(posted.title) && old.shown.getText().equals(posted.text)) return;
            hide(old);
        }
        // By the clock, because after the history was deleted no old id may come back: the server still has them.
        lastId = Math.max(lastId + 1, System.currentTimeMillis());
        Entry entry = new Entry(posted.key, Notification.newBuilder().setId(lastId).setApp(posted.app)
                .setTitle(posted.title).setText(posted.text).setAtMs(posted.atMs).setShowing(true).build());
        entries.add(entry);
        showing.put(entry.key, entry);
        while (entries.size() > MAX) {
            Entry oldest = entries.remove();
            showing.remove(oldest.key, oldest);
        }
        tell(entry);
    }

    private void hide(Entry entry) {
        showing.remove(entry.key);
        entry.shown = entry.shown.toBuilder().setShowing(false).build();
        tell(entry);
    }

    private void tell(Entry entry) {
        for (Consumer<Notification> listener : listeners) listener.accept(entry.shown);
        if (saving) return;
        // Many changes, one write. What is still showing is read again after a kill.
        saving = true;
        thread.schedule(this::save, saveAfterMs, TimeUnit.MILLISECONDS);
    }

    private void save() {
        saving = false;
        if (entries.isEmpty()) return;
        File fresh = new File(file.getPath() + ".new");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(fresh)))) {
            for (Entry entry : entries) {
                out.writeUTF(entry.key);
                byte[] shown = entry.shown.toByteArray();
                out.writeInt(shown.length);
                out.write(shown);
            }
        } catch (IOException e) {
            AppLog.w("notifications", "The history could not be saved: " + e.getClass().getSimpleName());
            return;
        }
        if (!fresh.renameTo(file)) AppLog.w("notifications", "The history could not be saved");
    }

    private void load() {
        if (!file.exists()) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            while (true) {
                String key = in.readUTF();
                byte[] shown = new byte[in.readInt()];
                in.readFully(shown);
                Entry entry = new Entry(key, Notification.parseFrom(shown));
                entries.add(entry);
                if (entry.shown.getShowing()) showing.put(key, entry);
                lastId = Math.max(lastId, entry.shown.getId());
            }
        } catch (EOFException e) {
            // The end.
        } catch (IOException | RuntimeException e) {
            AppLog.w("notifications", "The history is damaged: " + e.getClass().getSimpleName());
        }
    }
}
