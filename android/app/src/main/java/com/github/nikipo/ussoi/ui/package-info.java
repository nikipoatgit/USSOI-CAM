/**
 * The screens of the phone app. {@link com.github.nikipo.ussoi.ui.MainActivity} chooses the server, starts and stops
 * the service and shows its state; {@link com.github.nikipo.ussoi.ui.SettingsActivity} has everything else.
 * The screens write to {@code Settings}, give commands to {@code UssoiService} and follow {@code SessionStatus}.
 * They never talk to the server connection, the camera or the tunnels themselves.
 */
package com.github.nikipo.ussoi.ui;
