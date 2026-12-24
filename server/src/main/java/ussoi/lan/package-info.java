/**
 * Announces the server on the local network with mDNS, so that phones find it without typing an address.
 * {@link ussoi.lan.LanAnnouncer} is the main class. It asks {@link ussoi.lan.LanAddresses} for the addresses of this
 * computer again and again, and keeps one announcement running on each.
 */
package ussoi.lan;
