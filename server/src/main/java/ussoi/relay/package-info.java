/**
 * Joins a WebSocket of a phone to one of the admin who asked for it, and passes messages both ways.
 * {@link ussoi.relay.Relay} is one such pair, {@link ussoi.relay.RelayRegistry} holds the open ones of one kind, and
 * {@link ussoi.relay.RelaySocket} is the WebSocket at either end. The shell and the browsing of a phone's data are
 * built on this. A download uses only the socket for its phone side.
 */
package ussoi.relay;
