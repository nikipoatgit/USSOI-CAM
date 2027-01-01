package ussoi.mcp;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import ussoi.auth.FrameCipher;
import ussoi.auth.Tokens;
import ussoi.browse.BrowseSession;
import ussoi.db.EventLog;
import ussoi.device.DeviceSession;
import ussoi.mcp.PhoneTools.Failure;
import ussoi.relay.RelayRegistry;
import ussoi.shell.Shell;
import ussoi.v1.BrowseAccess;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;
import ussoi.v1.DownloadHeader;
import ussoi.v1.FolderEntry;
import ussoi.v1.ListFolder;
import ussoi.v1.OpenDownload;
import ussoi.v1.OpenPicture;
import ussoi.v1.OpenShell;
import ussoi.v1.Request;
import ussoi.v1.ShellMessage;
import ussoi.v1.ShellSize;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Pictures, files and the shell of a phone for an AI agent. Nothing of it is stored. It asks the phone for folders only,
 * never for messages, calls, notifications or contacts. The switches in the app count as for an admin.
 *
 * <p>A phone has one shell and one browsing at a time, and a new one ends the old. So agents wait for each other, and
 * are refused while an admin uses it. Methods may be called from any thread. Their results fail with a {@link Failure}.
 */
public final class PhoneAccess {
    /** Longest time for a folder, a file or a picture, after the phone has answered. */
    private static final int TRANSFER_LIMIT_S = 35;
    /** Most entries of a folder. */
    private static final int MAX_ENTRIES = 500;
    /** Output of a command, in bytes. What follows is not waited for. */
    private static final int MAX_OUTPUT = 48 * 1024;
    /** Time for the shell to get ready. */
    private static final int SHELL_START_S = 5;

    /**
     * A file or its part.
     *
     * @param size of the whole file, or -1 if the phone did not say
     */
    record Content(String name, long size, byte[] bytes) {}

    /** @param complete false if there are more entries */
    record Folder(List<FolderEntry> entries, boolean complete) {}

    /**
     * What a command did.
     *
     * @param exitCode null if it has not ended, and then it was stopped
     * @param cut whether it was stopped because it printed too much
     */
    record Output(String text, Integer exitCode, boolean cut) {}

    private final PhoneSockets sockets;
    private final RelayRegistry<BrowseSession> browseSessions;
    private final RelayRegistry<Shell> shells;
    private final EventLog events;
    /** The last piece of work with files, and with the shell, of each phone. The next one waits for it. */
    private final Map<String, CompletableFuture<?>> lastFiles = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<?>> lastShell = new ConcurrentHashMap<>();

    public PhoneAccess(PhoneSockets sockets, RelayRegistry<BrowseSession> browseSessions, RelayRegistry<Shell> shells,
                       EventLog events) {
        this.sockets = sockets;
        this.browseSessions = browseSessions;
        this.shells = shells;
        this.events = events;
    }

    // ---- Pictures and files ----

    /** Takes a picture with a camera. The result is a JPEG. */
    CompletableFuture<Content> photo(DeviceSession phone, String deviceId, String actor, String cameraId, int longSide) {
        return transfer(phone, deviceId, actor, 0, Integer.MAX_VALUE, id -> Request.newBuilder().setOpenPicture(
                OpenPicture.newBuilder().setDownloadId(id).setCameraId(cameraId).setLongSide(longSide)).build());
    }

    /** Gets a picture file of the phone as a JPEG that is not larger than asked. */
    CompletableFuture<Content> pictureFile(DeviceSession phone, String deviceId, String actor, String path, int longSide) {
        return transfer(phone, deviceId, actor, 0, Integer.MAX_VALUE, id -> Request.newBuilder().setOpenPicture(
                OpenPicture.newBuilder().setDownloadId(id).setPath(path).setLongSide(longSide)).build());
    }

    /** Gets a part of a file. The phone sends it from the beginning, so a far part takes long. */
    CompletableFuture<Content> file(DeviceSession phone, String deviceId, String actor, String path, int from, int most) {
        return transfer(phone, deviceId, actor, from, most, id -> Request.newBuilder().setOpenDownload(
                OpenDownload.newBuilder().setDownloadId(id).setPath(path)).build());
    }

    private CompletableFuture<Content> transfer(DeviceSession phone, String deviceId, String actor, int from, int most,
                                                Function<String, Request> request) {
        String id = Tokens.random(24);
        Transfer transfer = new Transfer(from, most);
        sockets.expect(id, deviceId, transfer);
        return finish(id, phone.sendRequest(request.apply(id), actor, () -> {}), transfer.result, TRANSFER_LIMIT_S);
    }

    /** Waits for the phone, then for the result, and closes the socket in any case. */
    private <T> CompletableFuture<T> finish(String id, CompletableFuture<Optional<String>> asked, CompletableFuture<T> result,
                                            int seconds) {
        return asked.thenCompose(problem -> {
            if (problem.isPresent()) throw new Failure(problem.get());
            return result.orTimeout(seconds, TimeUnit.SECONDS);
        }).handle((value, e) -> {
            sockets.close(id);
            if (e == null) return value;
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof TimeoutException) throw new Failure("The phone took too long. Its connection may be slow.");
            throw cause instanceof RuntimeException known ? known : new IllegalStateException(cause);
        });
    }

    /** Collects a {@link DownloadHeader}, then raw bytes. An empty message means complete. */
    private static final class Transfer extends PhoneSockets.End {
        private static final int MAX_BYTES = 8 * 1024 * 1024;
        private final CompletableFuture<Content> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int most;
        private int skip;
        private DownloadHeader header;

        Transfer(int from, int most) {
            this.skip = from;
            this.most = most;
        }

        @Override
        protected void received(byte[] message) {
            if (result.isDone()) return;
            if (header == null) {
                try {
                    header = DownloadHeader.parseFrom(message);
                } catch (InvalidProtocolBufferException e) {
                    result.completeExceptionally(new Failure("The phone sent something that cannot be read."));
                }
                return;
            }
            int left = Math.min(skip, message.length);
            skip -= left;
            bytes.write(message, left, Math.min(message.length - left, most - bytes.size()));
            if (message.length == 0 || bytes.size() == most) {
                result.complete(new Content(header.getFileName(), header.hasSizeBytes() ? header.getSizeBytes() : -1, bytes.toByteArray()));
            } else if (bytes.size() > MAX_BYTES) {
                result.completeExceptionally(new Failure("This is too large."));
            }
        }

        @Override
        protected void ended() {
            result.completeExceptionally(new Failure("The phone broke off. Try again."));
        }
    }

    // ---- Folders ----

    /** Lists a folder. An empty path gives the storages of the phone. */
    CompletableFuture<Folder> folder(DeviceSession phone, String deviceId, String actor, String path) {
        return inTurn(lastFiles, deviceId, () -> {
            if (browseSessions.isOpen(deviceId)) throw new Failure("An admin looks at the files of this phone now. Try again later.");
            String id = Tokens.random(24);
            Listing listing = new Listing(path);
            return finish(id, phone.openBrowseSession(id, actor, key -> {
                listing.cipher = key == null ? null : new FrameCipher(key);
                events.addSent("browse", "files", deviceId, actor);
                sockets.expect(id, deviceId, listing);
            }), listing.result, TRANSFER_LIMIT_S);
        });
    }

    /** Waits for the access, asks for one folder and collects the answer. */
    private static final class Listing extends PhoneSockets.End {
        private final CompletableFuture<Folder> result = new CompletableFuture<>();
        private final List<FolderEntry> entries = new ArrayList<>();
        private final String path;
        /** Null for an app that does not encrypt. Set before the phone is asked. */
        private volatile FrameCipher cipher;
        private boolean asked;

        Listing(String path) {
            this.path = path;
        }

        @Override
        protected void received(byte[] frame) {
            BrowseMessage message;
            try {
                message = BrowseMessage.parseFrom(cipher == null ? frame : cipher.open(frame));
            } catch (GeneralSecurityException | InvalidProtocolBufferException e) {
                result.completeExceptionally(new Failure("The phone sent something that cannot be read."));
                return;
            }
            if (message.hasAccess() && !asked) ask(message.getAccess().getFiles());
            else if (message.hasResponse()) answer(message.getResponse());
        }

        private void ask(BrowseAccess.State files) {
            if (files != BrowseAccess.State.STATE_READY) {
                result.completeExceptionally(new Failure("Files are off on this phone. Its user can turn them on in the app, under \"Phone data\"."));
                return;
            }
            asked = true;
            byte[] request = BrowseMessage.newBuilder().setRequest(BrowseRequest.newBuilder().setId(1)
                    .setListFolder(ListFolder.newBuilder().setPath(path))).build().toByteArray();
            send(cipher == null ? request : cipher.seal(request));
        }

        private void answer(BrowseResponse response) {
            if (response.hasError()) {
                result.completeExceptionally(new Failure(response.getError().getMessage()));
                return;
            }
            for (FolderEntry entry : response.getFolder().getEntriesList()) {
                if (entries.size() == MAX_ENTRIES) {
                    result.complete(new Folder(List.copyOf(entries), false));
                    return;
                }
                entries.add(entry);
            }
            if (response.getIsLast()) result.complete(new Folder(List.copyOf(entries), true));
        }

        @Override
        protected void ended() {
            result.completeExceptionally(new Failure("The phone broke off. Try again."));
        }
    }

    // ---- Shell ----

    /** Runs a command in a new shell, which ends with it. The command is logged, its output is not. */
    CompletableFuture<Output> run(DeviceSession phone, String deviceId, String actor, String command, int seconds) {
        return inTurn(lastShell, deviceId, () -> {
            if (shells.isOpen(deviceId)) throw new Failure("An admin uses the shell of this phone now. Try again later.");
            String id = Tokens.random(24);
            Run run = new Run(command, Tokens.random(8).replaceAll("[^A-Za-z0-9]", "x"));
            sockets.expect(id, deviceId, run);
            CompletableFuture.delayedExecutor(SHELL_START_S + seconds, TimeUnit.SECONDS).execute(run::timeIsOver);
            return finish(id, phone.sendRequest(Request.newBuilder().setOpenShell(OpenShell.newBuilder().setShellId(id)).build(), actor,
                    () -> events.addSent("shell", command, deviceId, actor)), run.result, SHELL_START_S + seconds + 5);
        });
    }

    /**
     * Types a command into a shell and cuts its output out of what the terminal shows, between two marks. In what is
     * typed the marks have quotes inside, so that the echo of the terminal is not taken for them.
     */
    private static final class Run extends PhoneSockets.End {
        private final CompletableFuture<Output> result = new CompletableFuture<>();
        private final String command;
        private final String begin;
        private final String end;
        private final String typedBegin;
        private final String typedEnd;
        private final ByteArrayOutputStream shown = new ByteArrayOutputStream();
        /** Where the output begins in {@link #shown}, or -1 before the shell is ready. */
        private int from = -1;

        Run(String command, String mark) {
            this.command = command;
            begin = "USSOI_A_" + mark;
            end = "USSOI_B_" + mark + "_";
            typedBegin = "USSOI\"\"_A_" + mark;
            typedEnd = "USSOI\"\"_B_" + mark + "_";
        }

        @Override
        protected void opened() {
            send(ShellMessage.newBuilder().setSize(ShellSize.newBuilder().setColumns(500).setRows(50)).build().toByteArray());
            type("set +o emacs +o vi 2>/dev/null; stty -echo 2>/dev/null; PS1=; PS2=; echo " + typedBegin + "\n");
        }

        private void type(String text) {
            send(ShellMessage.newBuilder().setData(ByteString.copyFromUtf8(text)).build().toByteArray());
        }

        @Override
        protected synchronized void received(byte[] frame) {
            if (result.isDone()) return;
            ShellMessage message;
            try {
                message = ShellMessage.parseFrom(frame);
            } catch (InvalidProtocolBufferException e) {
                result.completeExceptionally(new Failure("The phone sent something that cannot be read."));
                return;
            }
            if (message.hasExit()) {
                if (from < 0) result.completeExceptionally(new Failure("The shell did not start."));
                else result.complete(new Output(clean(text(from)), message.getExit().getCode(), false));
                return;
            }
            shown.writeBytes(message.getData().toByteArray());
            if (from < 0) {
                int at = text(0).indexOf(begin);
                if (at < 0) return;
                from = at + begin.length();
                // Without input, so that no program swallows the line with the mark.
                type("{\n" + command + "\n} </dev/null\necho " + typedEnd + "$?_\n");
                return;
            }
            String text = text(from);
            int at = text.lastIndexOf(end);
            int close = at < 0 ? -1 : text.indexOf('_', at + end.length());
            if (close > 0 && text.substring(at + end.length(), close).matches("\\d{1,3}")) {
                result.complete(new Output(clean(text.substring(0, at)), Integer.valueOf(text.substring(at + end.length(), close)), false));
            } else if (shown.size() - from > MAX_OUTPUT) {
                result.complete(new Output(clean(text), null, true));
            }
        }

        /** One character for each byte, so that places in it are those of the bytes. */
        private String text(int start) {
            return new String(shown.toByteArray(), StandardCharsets.ISO_8859_1).substring(start);
        }

        /** Without line ends and colours of a terminal. */
        private static String clean(String text) {
            return new String(text.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)
                    .replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "").replace("\r", "").strip();
        }

        private synchronized void timeIsOver() {
            if (from >= 0) result.complete(new Output(clean(text(from)), null, false));
            else result.completeExceptionally(new Failure("The shell of the phone did not get ready in time."));
        }

        @Override
        protected synchronized void ended() {
            result.completeExceptionally(new Failure("The shell ended. Its user may have switched it off, or an admin opened one."));
        }
    }

    // ---- One after the other ----

    private static <T> CompletableFuture<T> inTurn(Map<String, CompletableFuture<?>> last, String deviceId, Supplier<CompletableFuture<T>> work) {
        CompletableFuture<T> result = new CompletableFuture<>();
        CompletableFuture<?> before = last.put(deviceId, result);
        (before == null ? CompletableFuture.completedFuture(null) : before.handle((done, e) -> null))
                .thenCompose(nothing -> work.get()).whenComplete((value, e) -> {
                    last.remove(deviceId, result);
                    if (e == null) result.complete(value);
                    else result.completeExceptionally(e.getCause() == null ? e : e.getCause());
                });
        return result;
    }
}
