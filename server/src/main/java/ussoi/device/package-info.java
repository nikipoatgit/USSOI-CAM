/**
 * The live side of each phone: its control connection, the browsers that watch it, and the requests between them.
 * {@link ussoi.device.DeviceRegistry} holds one {@link ussoi.device.DeviceSession} for each phone. The session sends
 * state and telemetry of the phone to all browsers, and requests and signalling of a browser to the phone.
 * {@link ussoi.device.IceServerProvider} gives the STUN and TURN servers of a stream. Serial bytes, shells and
 * downloads do not pass through here.
 */
package ussoi.device;
