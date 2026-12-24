package ussoi.browse;

import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.db.UserStore.Session;
import ussoi.device.Peer;
import ussoi.relay.RelaySocket;
import ussoi.v1.DownloadHeader;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/**
 * One file or folder on its way from a phone to a browser, used once. The phone sends over a WebSocket, the browser
 * reads an HTTP answer. Nothing is stored.
 *
 * <p>{@link DownloadRegistry} creates it. State belongs to one event loop. The phone is read only while the browser
 * takes the bytes. As a {@link Peer} it ends with the login that asked for it.
 *
 * <p>The phone sends a {@link DownloadHeader}, then raw bytes, and an empty message when it is complete.
 */
public final class Download implements RelaySocket.Target, Peer {
    /**
     * The HTTP answer to the browser. Called on the event loop of the download. After {@link #start} it gets the bytes,
     * and at the end either {@link #complete} or {@link #fail}.
     */
    public interface Receiver {
        /** Begins the answer. The header has the file name, and the size if the phone knows it. */
        void start(DownloadHeader header);

        /** Takes over one reference to the bytes. */
        void write(ByteBuf bytes);

        /** All bytes were written. */
        void complete();

        /**
         * The download failed, perhaps before {@link #start}. The browser must not take what it has for the whole file.
         *
         * @param reason text for people
         */
        void fail(String reason);

        /** False while the browser does not take the bytes fast enough. See {@link Download#writabilityChanged}. */
        boolean isWritable();
    }

    /** Time for the browser to come after the phone has answered. */
    private static final int JOIN_LIMIT_S = 20;
    private static final Logger log = LoggerFactory.getLogger(Download.class);

    final String deviceId;
    final Session login;
    private final EventExecutor loop;
    private final Runnable onEnd;
    /** What arrived before the browser came, or before the reading of the phone stopped. */
    private final Queue<ByteBuf> waiting = new ArrayDeque<>();
    private Channel phone;
    private Receiver browser;
    /** First message of the phone, or {@code null} until it was passed on. */
    private DownloadHeader header;
    /** File bytes given to the browser so far. Compared with the size in the header. */
    private long passed;
    private boolean over;

    /**
     * Creates a download that waits for its phone and its browser.
     *
     * @param login the login that asked for it, the only one that may fetch it
     * @param onEnd runs once on the event loop when the download ends
     */
    Download(String deviceId, Session login, EventExecutor loop, Runnable onEnd) {
        this.deviceId = deviceId;
        this.login = login;
        this.loop = loop;
        this.onEnd = onEnd;
    }

    /** The phone has answered; now the browser must come within the time of {@link #JOIN_LIMIT_S}. */
    void ready() {
        loop.schedule(() -> {
            if (phone == null || browser == null) finish("It was not opened in time.");
        }, JOIN_LIMIT_S, TimeUnit.SECONDS);
    }

    // ---- Phone ----

    /** Joins the socket of the phone. A second one is closed. The browser comes through {@link #attach(Receiver)}. */
    @Override
    public void attach(Channel channel, boolean isPhone) {
        loop.execute(() -> {
            if (over || phone != null) {
                SocketHandler.close(channel, CloseCode.UNKNOWN_TARGET, "This has ended.");
                return;
            }
            phone = channel;
            applyBackpressure();
        });
    }

    @Override
    public void received(Channel from, ByteBuf payload) {
        ByteBuf bytes = payload.retain();
        loop.execute(() -> {
            if (over) {
                bytes.release();
                return;
            }
            waiting.add(bytes);
            passOn();
        });
    }

    @Override
    public void detach(Channel channel) {
        loop.execute(() -> {
            if (channel == phone) finish("The phone broke off the download.");
        });
    }

    // ---- Browser ----

    /** Joins the HTTP answer of the browser. A second one fails, and so does one after the end. */
    public void attach(Receiver receiver) {
        loop.execute(() -> {
            if (over || browser != null) {
                receiver.fail("This download has ended. Start it again.");
                return;
            }
            browser = receiver;
            log.info("{}: download of {} started", deviceId, login.userId());
            passOn();
        });
    }

    /** The connection of the browser closed. Ends the download if this receiver belongs to it. */
    public void browserLeft(Receiver receiver) {
        loop.execute(() -> {
            if (receiver == browser) finish("The browser stopped the download.");
        });
    }

    /** Call it when the phone socket or the browser can take more bytes again, or no longer. */
    @Override
    public void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    // ---- Both ----

    /** Does nothing. A download gets no control messages. */
    @Override
    public void send(byte[] envelope) {}

    /** Ends the download with a problem, such as the end of the login. The code is not used. */
    @Override
    public void close(int code, String reason) {
        loop.execute(() -> finish(reason));
    }

    /**
     * Gives the browser what is waiting. An empty message ends the download. If the phone named a size, more or fewer
     * bytes are a failure.
     */
    private void passOn() {
        while (!over && browser != null && !waiting.isEmpty()) {
            ByteBuf bytes = waiting.remove();
            if (header == null) {
                start(bytes);
            } else if (!bytes.isReadable()) {
                bytes.release();
                if (header.hasSizeBytes() && passed != header.getSizeBytes()) {
                    finish("The file changed while it was read.");
                } else {
                    finish(null);
                }
            } else {
                passed += bytes.readableBytes();
                if (header.hasSizeBytes() && passed > header.getSizeBytes()) {
                    bytes.release();
                    finish("The file changed while it was read.");
                } else {
                    browser.write(bytes);
                }
            }
        }
        applyBackpressure();
    }

    /** Reads the header and begins the answer to the browser. Releases the bytes. */
    private void start(ByteBuf bytes) {
        try {
            DownloadHeader sent = DownloadHeader.parseFrom(bytes.nioBuffer());
            if (sent.getSizeBytes() < 0) {
                finish("The phone sent a size that is not valid.");
                return;
            }
            header = sent;
            browser.start(header);
        } catch (InvalidProtocolBufferException e) {
            finish("A message of the phone could not be read.");
        } finally {
            bytes.release();
        }
    }

    /**
     * Ends the download on both sides. Only the first call counts.
     *
     * @param problem {@code null} if the download is complete
     */
    private void finish(String problem) {
        if (over) return;
        over = true;
        log.info("{}: download of {} ended after {} bytes: {}", deviceId, login.userId(), passed,
                problem == null ? "complete" : problem);
        waiting.forEach(ByteBuf::release);
        waiting.clear();
        if (browser != null) {
            if (problem == null) browser.complete();
            else browser.fail(problem);
        }
        if (phone != null) {
            phone.config().setAutoRead(true);  // to see the answer to the close
            SocketHandler.close(phone, CloseCode.NORMAL, problem == null ? "" : problem);
        }
        onEnd.run();
    }

    /** Reads the phone only while there is a browser that can take more. */
    private void applyBackpressure() {
        if (!over && phone != null) phone.config().setAutoRead(browser != null && browser.isWritable());
    }
}
