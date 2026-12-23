package ussoi.device;

import ussoi.auth.Role;

/** One browser connection to one device. */
public record Browser(String peerId, String userId, Role role, Peer peer) {}
