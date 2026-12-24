/**
 * Joins serial devices on the phone, over USB or Bluetooth, to the server, which relays the bytes to serial tools.
 * {@link com.github.nikipo.ussoi.tunnel.TunnelManager} is the main class and has one {@code Tunnel} for each selected
 * device. A {@code Tunnel} asks its {@code TunnelFsm} what to do next and makes a {@code TunnelAttempt} for each try.
 * The attempt moves raw bytes between a {@code SerialLink} and a WebSocket of its own, on its own threads.
 */
package com.github.nikipo.ussoi.tunnel;
