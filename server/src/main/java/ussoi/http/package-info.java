/**
 * Everything about an HTTP connection. {@link ussoi.http.HttpHandler} gets each request and passes it on: API calls to
 * {@link ussoi.http.Routes}, WebSocket upgrades to {@link ussoi.http.WebSocketUpgradeHandler}, the rest to
 * {@link ussoi.http.StaticFiles}. Handlers of API requests get a {@link ussoi.http.ApiRequest} and return a
 * {@link ussoi.http.ApiResponse}. The other classes limit what one client can use up.
 */
package ussoi.http;
