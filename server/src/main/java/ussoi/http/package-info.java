/**
 * Everything about an HTTP connection. {@link ussoi.http.HttpHandler} gets each request and passes it on: API calls to
 * {@link ussoi.http.Routes}, WebSocket upgrades to {@link ussoi.http.SocketGate}, the rest to
 * {@link ussoi.http.StaticFiles}. Handlers of API calls get a {@link ussoi.http.Call} and return a
 * {@link ussoi.http.Reply}. The other classes limit what one client can use up.
 */
package ussoi.http;
