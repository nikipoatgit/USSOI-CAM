package ussoi.ws;

import ussoi.db.UserStore.Session;
import ussoi.device.Peer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Which login each open browser socket belongs to, so that ending the login ends the socket. Whoever opens a socket
 * adds it and removes it when it closes. Safe to use from any thread.
 */
public final class LoginSocketRegistry {
    private final Map<Peer, Session> sockets = new ConcurrentHashMap<>();

    public void add(Peer peer, Session session) {
        sockets.put(peer, session);
    }

    public void remove(Peer peer) {
        sockets.remove(peer);
    }

    /** Closes the sockets of one login, after a logout. */
    public void closeSession(String tokenHash) {
        closeIf(s -> s.tokenHash().equals(tokenHash), "logged out");
    }

    /**
     * Closes the sockets of a user, after a new password or when the user is removed.
     *
     * @param keepTokenHash the login that may stay, or an empty string for none
     */
    public void closeUser(String userId, String keepTokenHash) {
        closeIf(s -> s.userId().equals(userId) && !s.tokenHash().equals(keepTokenHash), "please log in again");
    }

    /** The user's pages connect again and are checked again. */
    public void recheckUser(String userId) {
        sockets.forEach((peer, session) -> {
            if (session.userId().equals(userId)) peer.close(CloseCode.CHECK_AGAIN, "your rooms changed");
        });
    }

    /** Closes the sockets of logins whose time is over. The server calls it every minute. */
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
