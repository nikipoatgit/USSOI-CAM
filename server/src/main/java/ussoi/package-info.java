/**
 * The ground station. {@link ussoi.Main} loads the {@link ussoi.Config} and starts the {@link ussoi.Server}, which
 * builds every part and opens the ports. Phones and browsers connect over HTTP and WebSockets. The server checks who
 * may do what, relays messages and serial bytes between them, and serves the web UI. No video passes through it.
 */
package ussoi;
