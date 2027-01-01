package ussoi.api;

import com.fasterxml.jackson.databind.node.ArrayNode;
import ussoi.alerts.WebPush;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.PushStore;
import ussoi.db.PushStore.Subscription;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;

import java.util.concurrent.CompletableFuture;

/** What the rules of a phone noticed, and which browsers are told about it while no page is open. */
public final class AlertApi {
    private static final int MAX_ALERTS = 100;
    /** In characters. Push services use about 200 to 500. */
    private static final int MAX_ENDPOINT = 2_000;

    private final EventLog events;
    private final DeviceStore devices;
    private final PushStore subscriptions;
    private final WebPush push;

    public AlertApi(EventLog events, DeviceStore devices, PushStore subscriptions, WebPush push) {
        this.events = events;
        this.devices = devices;
        this.subscriptions = subscriptions;
        this.push = push;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/alerts/list", Role.VIEWER, this::list);
        routes.secured("/api/alerts/push-key", Role.VIEWER, request -> CompletableFuture.completedFuture(
                ApiResponse.of(ApiResponse.object().put("publicKey", push.publicKey()))));
        routes.secured("/api/alerts/subscribe", Role.VIEWER, this::subscribe);
        routes.secured("/api/alerts/unsubscribe", Role.VIEWER, request ->
                subscriptions.remove(request.raw("endpoint", MAX_ENDPOINT)).thenApply(n -> ApiResponse.ok()));
    }

    /** Answers with the alerts of a phone, newest first. The optional field {@code beforeId} asks for older ones. */
    private CompletableFuture<ApiResponse> list(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        long beforeId = request.body().path("beforeId").asLong(Long.MAX_VALUE);
        return devices.deviceOf(request.session().userId(), deviceId).thenCompose(device -> {
            if (device.isEmpty()) throw new ApiException(404, "There is no such phone.");
            return events.alerts(deviceId, beforeId, MAX_ALERTS);
        }).thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            for (EventLog.Alert a : all) {
                result.addObject().put("id", a.id()).put("timestamp", a.timestamp()).put("message", a.message());
            }
            return ApiResponse.of(result);
        });
    }

    private CompletableFuture<ApiResponse> subscribe(ApiRequest request) {
        Subscription subscription = new Subscription(request.raw("endpoint", MAX_ENDPOINT), request.raw("publicKey", 128),
                request.raw("auth", 64));
        if (!WebPush.isValid(subscription)) throw new ApiException(400, "This browser cannot get alerts from this server.");
        return subscriptions.add(request.session().userId(), subscription).thenApply(done -> ApiResponse.ok());
    }
}
