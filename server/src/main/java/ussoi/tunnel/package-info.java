/**
 * Relays raw serial bytes between a phone and the serial tools of users. {@link ussoi.tunnel.TunnelRegistry} holds all
 * tunnels, {@link ussoi.tunnel.Tunnel} joins the phone, one controller and any number of listeners, and
 * {@link ussoi.tunnel.TunnelSocket} is the WebSocket of any of them. The bytes are passed on as they are.
 */
package ussoi.tunnel;
