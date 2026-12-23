package ussoi.shell;

import io.netty.channel.EventLoopGroup;
import ussoi.auth.Tokens;
import ussoi.db.EventLog;
import ussoi.db.UserStore.Session;
import ussoi.ws.CloseCode;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** The open remote shells, at most one for each phone. */
public final class Shells {
    private final Map<String, Shell> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final EventLog events;

    public Shells(EventLoopGroup loops, EventLog events) {
        this.loops = loops;
        this.events = events;
    }

    public static String newId() {
        return Tokens.random(24);
    }

    /**
     * A shell that is open on this phone ends, so that a forgotten one never stands in the way. Call it on the event
     * loop of the phone right before the phone is asked, so that both see several openings in the same order.
     */
    public void open(String id, String deviceId, Session login) {
        end(deviceId, CloseCode.REPLACED, "Another shell was opened on this phone.");
        live.put(id, new Shell(id, deviceId, login.userId(), login.tokenHash(), loops.next(), events, () -> live.remove(id)));
    }

    public void cancel(String id) {
        Shell shell = live.get(id);
        if (shell != null) shell.end(CloseCode.NORMAL, "The phone did not open it.");
    }

    public Optional<Shell> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(live.get(id)).filter(shell -> shell.deviceId.equals(deviceId));
    }

    public Optional<Shell> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(live.get(id)).filter(shell -> shell.loginHash.equals(loginHash));
    }

    public void removeDevice(String deviceId) {
        end(deviceId, CloseCode.UNKNOWN_TARGET, "This phone was removed.");
    }

    private void end(String deviceId, int code, String reason) {
        for (Shell shell : live.values()) if (shell.deviceId.equals(deviceId)) shell.end(code, reason);
    }
}
