/**
 * One run of the phone app, from start to stop, and its control connection to the server.
 * {@link com.github.nikipo.ussoi.control.Session} is the main class: it owns the control thread and joins all
 * other parts.
 * {@link com.github.nikipo.ussoi.control.ConnectionFsm} decides when to log in, connect and retry. Requests of the
 * server go through {@link com.github.nikipo.ussoi.control.RequestRouter} to media, tunnels, shell and browsing.
 * Answers, state, events and telemetry go back through {@code Outbox}.
 */
package com.github.nikipo.ussoi.control;
