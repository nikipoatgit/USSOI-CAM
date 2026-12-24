/**
 * Reads what Android knows about the phone, and checks the permissions of the app.
 * {@link com.github.nikipo.ussoi.system.TelemetryReader} is the main class: it asks a reader for power, radio, traffic
 * and location, and joins their values to one telemetry message, which the session sends.
 * {@link com.github.nikipo.ussoi.system.DeviceDetails} describes the phone itself.
 */
package com.github.nikipo.ussoi.system;
