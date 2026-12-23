package ussoi.ws;

import ussoi.db.UserStore.Session;
import ussoi.device.Peer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Which login each open browser socket belongs to, so that ending the login ends the socket. */
public final class OpenLogins {
    private final Map<Peer, Session> sockets = new ConcurrentHashMap<>();

    public void add(Peer peer, Session session) {
        sockets.put(peer, session);
    }

    public void remove(Peer peer) {
        sockets.remove(peer);
    }

    public void closeSession(String tokenHash) {
        closeIf(s -> s.tokenHash().equals(tokenHash), "logged out");
    }

    public void closeUser(String userId, String keepTokenHash) {
        closeIf(s -> s.userId().equals(userId) && !s.tokenHash().equals(keepTokenHash), "please log in again");
    }

    /** The user's pages connect again and are checked again. */
    public void recheckUser(String userId) {
        sockets.forEach((peer, session) -> {
            if (session.userId().equals(userId)) peer.close(CloseCode.CHECK_AGAIN, "your rooms changed");
        });
    }

    public void closeExpired() {
        long now = System.currentTimeMillis();
        closeIf(s -> s.expiresAt() <= now, "login expired");
    }

    private void closeIf(Predicate<Session> ended, String reason) {
        sockets.forEach((peer, session) -> {
            if (ended.test(session)) peer.close(CloseCode.LOGIN_AGAIN, reason);
        });
    }
}
