/**
 * Finds the server and talks to it. {@link com.github.nikipo.ussoi.network.ServerDiscovery} looks for servers on the
 * local network, and {@link com.github.nikipo.ussoi.network.ServerAddress} turns the chosen or typed address into the
 * URL of each call. {@link com.github.nikipo.ussoi.network.ServerSocket} is the one WebSocket class that all other
 * parts use. The rest watches for network changes, explains errors and close codes, and checks for a newer app.
 */
package com.github.nikipo.ussoi.network;
