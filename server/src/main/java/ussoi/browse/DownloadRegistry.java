package ussoi.browse;

import io.netty.channel.EventLoopGroup;
import ussoi.db.UserStore.Session;
import ussoi.ws.CloseCode;
import ussoi.ws.LoginSocketRegistry;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The running downloads of all phones. The phone limits its own; this only keeps the sum of all phones reasonable.
 * Methods may be called from any thread.
 *
 * <p>Order of calls: {@link #open}, then the phone is asked, then {@link #ready} or {@link #cancel}.
 */
public final class DownloadRegistry {
    /** Most downloads at a time on the whole server. */
    private static final int MAX = 100;

    /** The running downloads by id. */
    private final Map<String, Download> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final LoginSocketRegistry logins;

    public DownloadRegistry(EventLoopGroup loops, LoginSocketRegistry logins) {
        this.loops = loops;
        this.logins = logins;
    }

    /** True if no other download should be opened. The caller checks it; {@link #open} does not. */
    public boolean full() {
        return live.size() >= MAX;
    }

    /**
     * Creates a download. Call it before the phone is asked, because the phone opens its socket before it answers.
     *
     * @param id new random id, which phone and browser name when they connect
     * @param login the download ends with this login
     */
    public void open(String id, String deviceId, Session login) {
        Download[] self = new Download[1];
        self[0] = new Download(deviceId, login, loops.next(), () -> {
            live.remove(id);
            logins.remove(self[0]);
        });
        live.put(id, self[0]);
        logins.add(self[0], login);
    }

    /** The phone has answered that it is sending. The browser has a limited time to come. */
    public void ready(String id) {
        Download download = live.get(id);
        if (download != null) download.ready();
    }

    /** Ends a download that the phone did not open. An unknown id is ignored. */
    public void cancel(String id) {
        Download download = live.get(id);
        if (download != null) download.close(CloseCode.NORMAL, "The phone did not open it.");
    }

    /** Finds a download for the socket of a phone. Empty if the id is not known or belongs to another phone. */
    public Optional<Download> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(live.get(id)).filter(download -> download.deviceId.equals(deviceId));
    }

    /**
     * Finds a download for a browser. Empty if the id is not known or another login asked for it.
     *
     * @param loginHash hash of the session token
     */
    public Optional<Download> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(live.get(id)).filter(download -> download.login.tokenHash().equals(loginHash));
    }

    /** Ends the downloads of a phone that was removed. */
    public void removeDevice(String deviceId) {
        for (Download download : live.values()) {
            if (download.deviceId.equals(deviceId)) download.close(CloseCode.UNKNOWN_TARGET, "This phone was removed.");
        }
    }
}
