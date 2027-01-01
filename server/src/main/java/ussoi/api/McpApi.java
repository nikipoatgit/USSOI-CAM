package ussoi.api;

import com.fasterxml.jackson.databind.node.ArrayNode;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;

import java.util.concurrent.CompletableFuture;

/** Lets admins give AI agents a link to a phone. The agents themselves use {@link ussoi.mcp.McpEndpoint}. */
public final class McpApi {
    private final McpStore links;
    private final EventLog events;

    public McpApi(McpStore links, EventLog events) {
        this.links = links;
        this.events = events;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/mcp/list", Role.ADMIN, request -> list());
        routes.secured("/api/admin/mcp/create", Role.ADMIN, this::create);
        routes.secured("/api/admin/mcp/update", Role.ADMIN, this::update);
        routes.secured("/api/admin/mcp/delete", Role.ADMIN, this::delete);
    }

    private CompletableFuture<ApiResponse> list() {
        return links.all().thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            for (McpStore.Link link : all) {
                result.addObject().put("deviceId", link.deviceId()).put("name", link.deviceName()).put("token", link.token())
                        .put("userId", link.userId()).put("enabled", link.enabled()).put("canControl", link.canControl())
                        .put("lastUsedAt", link.lastUsedAt());
            }
            return ApiResponse.of(result);
        });
    }

    private CompletableFuture<ApiResponse> create(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        boolean canControl = flag(request, "canControl");
        return links.add(deviceId, request.session().userId(), canControl).thenApply(added -> {
            if (!added) throw new ApiException(409, "This phone has an MCP link already, or it was removed.");
            return done(request, deviceId, "added an MCP link" + access(true, canControl));
        });
    }

    private CompletableFuture<ApiResponse> update(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        boolean enabled = flag(request, "enabled");
        boolean canControl = flag(request, "canControl");
        return links.update(deviceId, enabled, canControl).thenApply(changed -> {
            if (!changed) throw new ApiException(404, "This phone has no MCP link.");
            return done(request, deviceId, "changed the MCP link" + access(enabled, canControl));
        });
    }

    private CompletableFuture<ApiResponse> delete(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        return links.remove(deviceId).thenApply(removed -> {
            if (!removed) throw new ApiException(404, "This phone has no MCP link.");
            return done(request, deviceId, "removed the MCP link");
        });
    }

    private ApiResponse done(ApiRequest request, String deviceId, String what) {
        events.add(EventLog.Level.INFO, "admin", what, deviceId, request.session().userId(), null);
        return ApiResponse.ok();
    }

    private static String access(boolean enabled, boolean canControl) {
        return !enabled ? ": off" : canControl ? ": may control" : ": may only look";
    }

    private static boolean flag(ApiRequest request, String field) {
        if (!request.body().path(field).isBoolean()) throw new ApiException(400, "\"" + field + "\" is missing.");
        return request.body().get(field).booleanValue();
    }
}
