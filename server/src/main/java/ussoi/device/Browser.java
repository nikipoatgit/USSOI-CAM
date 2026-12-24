package ussoi.device;

import ussoi.auth.Role;

/**
 * One browser connection to one phone. The same user may have several, for example one for each open page.
 *
 * @param peerId random id of this connection, made by the server. The phone sees it as the owner of a stream
 * @param userId the user who is logged in
 * @param role the role at the time of connecting
 * @param peer the control socket of the browser
 */
public record Browser(String peerId, String userId, Role role, Peer peer) {}
