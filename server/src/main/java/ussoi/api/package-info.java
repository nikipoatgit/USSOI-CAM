/**
 * Handlers of the {@code POST /api} requests. Each class adds its paths to {@link ussoi.http.Routes}, which checks the
 * login and the role before a handler runs. A handler reads the fields of its {@link ussoi.http.ApiRequest}, asks the
 * stores or the live sessions, and answers with a {@link ussoi.http.ApiResponse} or throws an
 * {@link ussoi.http.ApiException}. Requests with a password go through {@link ussoi.api.SealedRequests} first.
 */
package ussoi.api;
