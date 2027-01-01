package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerSocket;

import com.google.protobuf.ByteString;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okhttp3.OkHttpClient;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import ussoi.v1.BrowseAccess;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;
import ussoi.v1.Contact;
import ussoi.v1.ContactList;
import ussoi.v1.DownloadHeader;
import ussoi.v1.ErrorCode;
import ussoi.v1.FolderEntry;
import ussoi.v1.ListContacts;
import ussoi.v1.ListFolder;
import ussoi.v1.Notification;
import ussoi.v1.Response;
import ussoi.v1.SyncMessages;

/** Real sockets and files on this computer; only what Android would give is a fake. */
public class BrowseManagerTest {

    private static final int WAIT_S = 5;
    private static final BrowseAccess.State OFF = BrowseAccess.State.STATE_OFF;
    private static final BrowseAccess.State READY = BrowseAccess.State.STATE_READY;
    private static final byte[] KEY = random(32);

    @Rule
    public final Timeout timeout = Timeout.seconds(30);
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    private final MockWebServer server = new MockWebServer();
    private final OkHttpClient client = new OkHttpClient();
    private final ScheduledExecutorService control = Executors.newSingleThreadScheduledExecutor();
    private final BlockingQueue<Response> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<Boolean> changes = new LinkedBlockingQueue<>();
    private final CountDownLatch sourceClosed = new CountDownLatch(1);
    private final CountDownLatch slowFolder = new CountDownLatch(1);
    private volatile BrowseAccess access = BrowseAccess.newBuilder().setFiles(READY).setMessages(OFF).setCalls(READY)
            .setNotifications(READY).setContacts(READY).build();
    private volatile Consumer<Notification> later;
    private File storage;
    private BrowseManager browse;

    @Before
    public void setUp() throws IOException {
        server.start();
        storage = temp.newFolder("storage").getCanonicalFile();
        ServerAddress address = ServerAddress.parse(server.url("/").toString());
        SharedFiles files = new SharedFiles(() -> Collections.singletonList(new SharedFiles.Root("Internal storage", storage)),
                "/Android/data/own", path -> {
            File file = new File(path);
            return FolderEntry.newBuilder().setIsFolder(file.isDirectory()).setSizeBytes(file.length());
        });
        browse = new BrowseManager(new Direct(), () -> access, BrowseManagerTest::openKey, () -> false, files, notifications -> {
            later = notifications;
            return new FakeSource(files);
        }, (id, events) -> new ServerSocket(client, address.browseUrl(id), "secret", events),
                (id, events) -> new ServerSocket(client, address.downloadUrl(id), "secret", events),
                () -> changes.add(browse.isOpen()));
    }

    @After
    public void tearDown() {
        slowFolder.countDown();
        control.execute(browse::close);
        control.shutdown();
        client.dispatcher().executorService().shutdown();
        server.close();
    }

    // ---- Session ----

    @Test
    public void refusesWhileEverythingIsOff() throws Exception {
        access = BrowseAccess.newBuilder().setFiles(OFF).setMessages(OFF).setCalls(OFF).setNotifications(OFF).setContacts(OFF).build();
        open("b1");
        assertEquals(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, answer().getError().getCode());
        download("/x");
        assertEquals(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, answer().getError().getCode());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void saysWhatIsAllowedFirstAndAgainWhenItChanges() throws Exception {
        Remote remote = opened();
        assertEquals("/ws/device/browse?browseSessionId=b1", server.takeRequest().getTarget());
        assertEquals(access, remote.next().getAccess());
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        access = access.toBuilder().setContacts(OFF).build();
        assertEquals(OFF, remote.next().getAccess().getContacts());
        remote.ask(BrowseRequest.newBuilder().setId(1).setListContacts(ListContacts.getDefaultInstance()));
        assertEquals(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, remote.next().getResponse().getError().getCode());
    }

    @Test
    public void aServerThatDoesNotEncryptGetsOnlyFiles() throws Exception {
        Remote remote = expectSocket();
        remote.encrypted = false;
        open("b1", "");
        assertTrue(answer().hasOk());
        BrowseAccess told = remote.next().getAccess();
        assertEquals(READY, told.getFiles());
        assertEquals(OFF, told.getCalls());
        assertEquals(OFF, told.getNotifications());
        access = access.toBuilder().setMessages(READY).build();
        Thread.sleep(700);
        remote.ask(BrowseRequest.newBuilder().setId(1).setListContacts(ListContacts.getDefaultInstance()));
        assertEquals(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, remote.next().getResponse().getError().getCode());
        later.accept(Notification.newBuilder().setId(7).build());
        assertNull(remote.received.poll(300, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aKeyThatDoesNotOpenStartsNothing() throws Exception {
        open("b1", "sealed for b2");
        assertEquals(ErrorCode.ERROR_CODE_INTERNAL, answer().getError().getCode());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void endsWhenARequestIsNotEncrypted() throws Exception {
        Remote remote = opened();
        remote.encrypted = false;
        remote.ask(BrowseRequest.newBuilder().setId(1).setListContacts(ListContacts.getDefaultInstance()));
        assertTrue(remote.ended.await(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void answersInOrderInSmallParts() throws Exception {
        for (int i = 0; i < 450; i++) assertTrue(new File(storage, "f" + i).createNewFile());
        Remote remote = opened();
        remote.next();
        remote.ask(BrowseRequest.newBuilder().setId(1).setListFolder(ListFolder.newBuilder().setPath(storage.getPath())));
        remote.ask(BrowseRequest.newBuilder().setId(2).setSyncMessages(SyncMessages.getDefaultInstance()));
        remote.ask(BrowseRequest.newBuilder().setId(3).setListContacts(ListContacts.getDefaultInstance()));
        int entries = 0;
        for (int part = 1; part <= 3; part++) {
            BrowseResponse response = remote.next().getResponse();
            assertEquals(1, response.getId());
            assertEquals(part == 3, response.getIsLast());
            entries += response.getFolder().getEntriesCount();
        }
        assertEquals(450, entries);
        BrowseResponse refused = remote.next().getResponse();
        assertEquals(2, refused.getId());
        assertTrue(refused.getIsLast() && refused.hasError());
        BrowseResponse contacts = remote.next().getResponse();
        assertEquals(3, contacts.getId());
        assertEquals("Ada", contacts.getContacts().getContacts(0).getName());
    }

    @Test
    public void aKnownListIsNotSentAgain() throws Exception {
        assertTrue(new File(storage, "a").createNewFile());
        ListFolder.Builder folder = ListFolder.newBuilder().setPath(storage.getPath());
        Remote remote = opened();
        remote.next();
        remote.ask(BrowseRequest.newBuilder().setId(1).setListFolder(folder));
        BrowseResponse first = remote.next().getResponse();
        assertFalse(first.getUnchanged());
        assertEquals(16, first.getFingerprint().size());
        remote.ask(BrowseRequest.newBuilder().setId(2).setListFolder(folder)
                .setKnownFingerprint(first.getFingerprint()));
        BrowseResponse same = remote.next().getResponse();
        assertTrue(same.getUnchanged() && same.getIsLast());
        assertFalse(same.hasFolder());
        assertTrue(new File(storage, "b").createNewFile());
        remote.ask(BrowseRequest.newBuilder().setId(3).setListFolder(folder)
                .setKnownFingerprint(first.getFingerprint()));
        assertEquals(2, remote.next().getResponse().getFolder().getEntriesCount());
    }

    @Test
    public void aNewFolderEndsTheOlderOne() throws Exception {
        Remote remote = opened();
        remote.next();
        remote.ask(BrowseRequest.newBuilder().setId(1).setListFolder(ListFolder.newBuilder().setPath("slow")));
        remote.ask(BrowseRequest.newBuilder().setId(2).setListFolder(ListFolder.getDefaultInstance()));
        BrowseResponse old = remote.next().getResponse();
        assertEquals(1, old.getId());
        assertTrue(old.getIsLast());
        assertEquals(0, old.getFolder().getEntriesCount());
        assertEquals("Internal storage", remote.next().getResponse().getFolder().getEntries(0).getName());
    }

    @Test
    public void tooManyRequestsAreRefused() throws Exception {
        Remote remote = opened();
        remote.next();
        remote.ask(BrowseRequest.newBuilder().setId(1).setListContacts(ListContacts.newBuilder()));
        for (int id = 2; id < 60; id++) {
            remote.ask(BrowseRequest.newBuilder().setId(id).setListFolder(ListFolder.newBuilder().setPath("wait")));
        }
        remote.next();
        Thread.sleep(300);
        slowFolder.countDown();
        int busy = 0;
        for (int id = 2; id < 60; id++) {
            BrowseResponse response = remote.next().getResponse();
            if (response.getError().getCode() == ErrorCode.ERROR_CODE_BUSY) busy++;
        }
        assertTrue("busy " + busy, busy >= 40);
    }

    @Test
    public void newNotificationsFollowByThemselves() throws Exception {
        Remote remote = opened();
        remote.next();
        later.accept(Notification.newBuilder().setId(7).build());
        assertEquals(7, remote.next().getNotification().getId());
    }

    @Test
    public void aNewSessionReplacesTheOld() throws Exception {
        opened();
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        expectSocket();
        open("b2");
        assertTrue(answer().hasOk());
        assertTrue(sourceClosed.await(WAIT_S, TimeUnit.SECONDS));
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void endsWithTheSocket() throws Exception {
        Remote remote = opened();
        remote.socket().close(1000, "The browser left.");
        assertTrue(sourceClosed.await(WAIT_S, TimeUnit.SECONDS));
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
    }

    // ---- Downloads ----

    @Test
    public void aFileArrivesExactlyAndThenAnEmptyFrame() throws Exception {
        byte[] content = random(300_000);
        Files.write(new File(storage, "a.bin").toPath(), content);
        Remote remote = expectSocket();
        download(storage + "/a.bin");
        assertTrue(answer().hasOk());
        DownloadHeader header = DownloadHeader.parseFrom(remote.frame().toByteArray());
        assertEquals("a.bin", header.getFileName());
        assertEquals(content.length, header.getSizeBytes());
        assertArrayEquals(content, remote.rest());
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void anEmptyFileIsOnlyAnEmptyFrame() throws Exception {
        assertTrue(new File(storage, "empty").createNewFile());
        Remote remote = expectSocket();
        download(storage + "/empty");
        assertTrue(DownloadHeader.parseFrom(remote.frame().toByteArray()).hasSizeBytes());
        assertEquals(0, remote.rest().length);
    }

    @Test
    public void aFolderIsAZipThatNamesWhatIsMissing() throws Exception {
        File camera = new File(storage, "Camera");
        assertTrue(new File(camera, "old/none").mkdirs());
        byte[] photo = random(300_000);
        Files.write(new File(camera, "old/p.jpg").toPath(), photo);
        Files.write(new File(camera, "ä.txt").toPath(), "hello".getBytes());
        Files.createSymbolicLink(new File(camera, "loop").toPath(), camera.toPath());
        Remote remote = expectSocket();
        download(camera.getPath());
        assertTrue(answer().hasOk());
        DownloadHeader header = DownloadHeader.parseFrom(remote.frame().toByteArray());
        assertEquals("Camera.zip", header.getFileName());
        assertFalse(header.hasSizeBytes());
        Map<String, byte[]> found = unzip(remote.rest());
        assertEquals("[Camera/, Camera/old/, Camera/old/none/, Camera/old/p.jpg, Camera/ä.txt, not-included.txt]",
                found.keySet().toString());
        assertArrayEquals(photo, found.get("Camera/old/p.jpg"));
        assertEquals("Camera/loop\n", new String(found.get("not-included.txt")));
    }

    @Test
    public void nothingOutsideTheSharedStorage() throws Exception {
        File secret = temp.newFile("secret").getCanonicalFile();
        File own = new File(storage, "Android/data/own");
        assertTrue(own.mkdirs());
        Files.createSymbolicLink(new File(storage, "link").toPath(), secret.toPath());
        for (String path : Arrays.asList(secret.getPath(), storage + "/../secret", storage + "/link", own.getPath(),
                storage + "/android/DATA/own/x", storage + "x", "", "/")) {
            download(path);
            assertEquals(path, ErrorCode.ERROR_CODE_ANDROID_PERMISSION, answer().getError().getCode());
        }
        download(storage + "/none");
        assertEquals(ErrorCode.ERROR_CODE_NOT_FOUND, answer().getError().getCode());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void goesOnWithoutASessionButStopsUnfinishedWhenTurnedOff() throws Exception {
        try (java.io.RandomAccessFile big = new java.io.RandomAccessFile(new File(storage, "big"), "rw")) {
            big.setLength(2_000_000_000L);
        }
        Remote remote = expectSocket();
        download(storage + "/big");
        assertTrue(answer().hasOk());
        control.execute(browse::closeSession);
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertNull(changes.poll(700, TimeUnit.MILLISECONDS));
        access = access.toBuilder().setFiles(OFF).build();
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertTrue(remote.ended.await(WAIT_S, TimeUnit.SECONDS));
        for (okio.ByteString frame : remote.received) assertTrue(frame.size() > 0);
    }

    @Test
    public void aFourthDownloadHasToWait() throws Exception {
        try (java.io.RandomAccessFile big = new java.io.RandomAccessFile(new File(storage, "big"), "rw")) {
            big.setLength(2_000_000_000L);
        }
        for (int i = 0; i < 3; i++) {
            expectSocket();
            download(storage + "/big");
            assertTrue(answer().hasOk());
        }
        download(storage + "/big");
        assertEquals(ErrorCode.ERROR_CODE_BUSY, answer().getError().getCode());
    }

    // ---- Helpers ----

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new Random(1).nextBytes(bytes);
        return bytes;
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws IOException {
        Map<String, byte[]> found = new TreeMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int count = in.read(buffer); count > 0; count = in.read(buffer)) out.write(buffer, 0, count);
                found.put(entry.getName(), out.toByteArray());
            }
        }
        return found;
    }

    private Remote opened() throws Exception {
        Remote remote = expectSocket();
        open("b1");
        assertTrue(answer().hasOk());
        return remote;
    }

    /** What the server does with the key of the phone, without the encryption. */
    private static byte[] openKey(String id, ByteString sealed) throws GeneralSecurityException {
        if (!sealed.toStringUtf8().equals("sealed for " + id)) throw new GeneralSecurityException("another session");
        return KEY;
    }

    private void open(String id) {
        open(id, "sealed for " + id);
    }

    private void open(String id, String sealedKey) {
        control.execute(() -> browse.open(id, ByteString.copyFromUtf8(sealedKey), answers::add));
    }

    private void download(String path) {
        control.execute(() -> browse.download("d1", path, answers::add));
    }

    private Response answer() throws InterruptedException {
        Response answer = answers.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull(answer);
        return answer;
    }

    private Remote expectSocket() {
        Remote remote = new Remote();
        server.enqueue(new MockResponse.Builder().webSocketUpgrade(remote).build());
        return remote;
    }

    private final class FakeSource implements BrowseSource {
        private final SharedFiles files;

        FakeSource(SharedFiles files) {
            this.files = files;
        }

        @Override
        public void read(BrowseRequest request, Sink sink) throws IOException, InterruptedException {
            if (request.hasListContacts()) {
                sink.send(BrowseResponse.newBuilder().setContacts(ContactList.newBuilder()
                        .addContacts(Contact.newBuilder().setName("Ada"))), true);
            } else if (request.getListFolder().getPath().equals("slow")) {
                while (sink.isWanted()) Thread.sleep(5);
            } else if (request.getListFolder().getPath().equals("wait")) {
                slowFolder.await();
            } else {
                files.list(request.getListFolder().getPath(), request.getKnownFingerprint(), sink);
            }
        }

        @Override
        public void close() {
            sourceClosed.countDown();
        }
    }

    private final class Direct implements Scheduler {
        @Override
        public void post(Runnable work) {
            control.execute(work);
        }

        @Override
        public Task after(long delayMs, Runnable work) {
            ScheduledFuture<?> task = control.schedule(work, delayMs, TimeUnit.MILLISECONDS);
            return () -> task.cancel(false);
        }
    }

    private static final class Remote extends WebSocketListener {
        final BlockingQueue<okio.ByteString> received = new LinkedBlockingQueue<>();
        final CountDownLatch opened = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(1);
        /** Whether the messages of a session are encrypted. Downloads never are. */
        boolean encrypted = true;
        private long sent;
        private long read;
        private volatile WebSocket ws;

        @Override
        public void onOpen(WebSocket socket, okhttp3.Response response) {
            ws = socket;
            opened.countDown();
        }

        @Override
        public void onMessage(WebSocket socket, okio.ByteString bytes) {
            received.add(bytes);
        }

        @Override
        public void onClosing(WebSocket socket, int code, String reason) {
            socket.close(1000, null);
            ended.countDown();
        }

        @Override
        public void onFailure(WebSocket socket, Throwable error, okhttp3.Response response) {
            ended.countDown();
        }

        WebSocket socket() throws InterruptedException {
            assertTrue(opened.await(WAIT_S, TimeUnit.SECONDS));
            return ws;
        }

        void ask(BrowseRequest.Builder request) throws Exception {
            byte[] message = BrowseMessage.newBuilder().setRequest(request).build().toByteArray();
            socket().send(okio.ByteString.of(encrypted ? run(Cipher.ENCRYPT_MODE, 2, sent++, message) : message));
        }

        okio.ByteString frame() throws InterruptedException {
            okio.ByteString frame = received.poll(WAIT_S, TimeUnit.SECONDS);
            assertNotNull(frame);
            return frame;
        }

        BrowseMessage next() throws Exception {
            byte[] frame = frame().toByteArray();
            return BrowseMessage.parseFrom(encrypted ? run(Cipher.DECRYPT_MODE, 1, read++, frame) : frame);
        }

        private static byte[] run(int mode, int use, long number, byte[] input) throws GeneralSecurityException {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] nonce = ByteBuffer.allocate(12).put(0, (byte) use).putLong(4, number).array();
            cipher.init(mode, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, nonce));
            return cipher.doFinal(input);
        }

        byte[] rest() throws Exception {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (okio.ByteString frame = frame(); frame.size() > 0; frame = frame()) {
                assertTrue(frame.size() <= 64 * 1024);
                out.write(frame.toByteArray());
            }
            return out.toByteArray();
        }
    }
}
