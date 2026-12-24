/**
 * What all WebSockets have in common. {@link ussoi.ws.SocketHandler} is the base with heartbeat and closing.
 * {@link ussoi.ws.ControlSocket} turns frames into messages for the session of a phone. {@link ussoi.ws.OpenLogins}
 * closes the sockets of a login that has ended. {@code ussoi.http.SocketGate} decides who may open one.
 */
package ussoi.ws;
