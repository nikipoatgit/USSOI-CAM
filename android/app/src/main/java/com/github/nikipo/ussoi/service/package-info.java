/**
 * The foreground service that keeps the app running, and what brings it back.
 * {@link com.github.nikipo.ussoi.service.UssoiService} is the main class: it owns one session from start to stop.
 * {@link com.github.nikipo.ussoi.service.ServiceRestartReceiver} starts it again after a reboot, an update or a kill.
 * The screens send commands to the service and read {@link com.github.nikipo.ussoi.service.SessionStatus}.
 */
package com.github.nikipo.ussoi.service;
