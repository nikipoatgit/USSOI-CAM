package ussoi.browse;

import io.netty.channel.EventLoopGroup;
import ussoi.db.UserStore.Session;
import ussoi.ws.CloseCode;
import ussoi.ws.OpenLogins;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** The running downloads. The phone limits its own; this only keeps the sum of all phones reasonable. */
public final class Downloads {
    private static final int MAX = 100;

    private final Map<String, Download> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final OpenLogins logins;

    public Downloads(EventLoopGroup loops, OpenLogins logins) {
        this.loops = loops;
        this.logins = logins;
    }

    public boolean full() {
        return live.size() >= MAX;
    }

    /** Call it before the phone is asked. */
    public void open(String id, String deviceId, Session login) {
        Download[] self = new Download[1];
        self[0] = new Download(deviceId, login, loops.next(), () -> {
            live.remove(id);
            logins.remove(self[0]);
        });
        live.put(id, self[0]);
        logins.add(self[0], login);
    }

    /** The phone has answered that it is sending. */
    public void ready(String id) {
        Download download = live.get(id);
        if (download != null) download.ready();
    }

    public void cancel(String id) {
        Download download = live.get(id);
        if (download != null) download.close(CloseCode.NORMAL, "The phone did not open it.");
    }

    public Optional<Download> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(live.get(id)).filter(download -> download.deviceId.equals(deviceId));
    }

    public Optional<Download> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(live.get(id)).filter(download -> download.login.tokenHash().equals(loginHash));
    }

    public void removeDevice(String deviceId) {
        for (Download download : live.values()) {
            if (download.deviceId.equals(deviceId)) download.close(CloseCode.UNKNOWN_TARGET, "This phone was removed.");
        }
    }
}
