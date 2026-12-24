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
import ussoi.v1.DownloadHead;
import ussoi.v1.Envelope;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.TimeUnit;

/**
 * One file or folder on its way from a phone to a browser, used once. State belongs to one event loop. The phone is
 * read only while the browser takes the bytes. As a Peer it ends with the login that asked for it.
 */
public final class Download implements RelaySocket.Target, Peer {
    /** The HTTP answer to the browser. */
    public interface Receiver {
        void start(DownloadHead head);

        /** Takes over one reference to the bytes. */
        void write(ByteBuf bytes);

        void complete();

        /** The browser must not take what it has for the whole file. */
        void fail(String reason);

        boolean isWritable();
    }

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
    private DownloadHead head;
    private long passed;
    private boolean over;

    Download(String deviceId, Session login, EventExecutor loop, Runnable onEnd) {
        this.deviceId = deviceId;
        this.login = login;
        this.loop = loop;
        this.onEnd = onEnd;
    }

    /** The phone has answered; now the browser must come. */
    void ready() {
        loop.schedule(() -> {
            if (phone == null || browser == null) finish("It was not opened in time.");
        }, JOIN_LIMIT_S, TimeUnit.SECONDS);
    }

    // ---- Phone ----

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

    public void browserLeft(Receiver receiver) {
        loop.execute(() -> {
            if (receiver == browser) finish("The browser stopped the download.");
        });
    }

    @Override
    public void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    // ---- Both ----

    @Override
    public void send(Envelope envelope) {}

    @Override
    public void close(int code, String reason) {
        loop.execute(() -> finish(reason));
    }

    private void passOn() {
        while (!over && browser != null && !waiting.isEmpty()) {
            ByteBuf bytes = waiting.remove();
            if (head == null) {
                start(bytes);
            } else if (!bytes.isReadable()) {
                bytes.release();
                if (head.hasSizeBytes() && passed != head.getSizeBytes()) finish("The file changed while it was read.");
                else finish(null);
            } else {
                passed += bytes.readableBytes();
                if (head.hasSizeBytes() && passed > head.getSizeBytes()) {
                    bytes.release();
                    finish("The file changed while it was read.");
                } else {
                    browser.write(bytes);
                }
            }
        }
        applyBackpressure();
    }

    private void start(ByteBuf bytes) {
        try {
            DownloadHead sent = DownloadHead.parseFrom(bytes.nioBuffer());
            if (sent.getSizeBytes() < 0) {
                finish("The phone sent a size that is not valid.");
                return;
            }
            head = sent;
            browser.start(head);
        } catch (InvalidProtocolBufferException e) {
            finish("A message of the phone could not be read.");
        } finally {
            bytes.release();
        }
    }

    /** @param problem null if the download is complete */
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

    private void applyBackpressure() {
        if (!over && phone != null) phone.config().setAutoRead(browser != null && browser.isWritable());
    }
}
