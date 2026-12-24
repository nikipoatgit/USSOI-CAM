/**
 * The remote shell that an admin can open on this phone, if its user allows it.
 * {@link com.github.nikipo.ussoi.shell.ShellManager} is the main class and keeps one shell at a time. Input goes from
 * the socket to the terminal and output goes from the terminal to the socket. The shell has a socket of its own, which
 * gives way to commands, telemetry and video.
 */
package com.github.nikipo.ussoi.shell;
