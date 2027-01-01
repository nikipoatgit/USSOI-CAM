package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.db.McpStore.Rights;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Lets admins give AI agents links: one shared link to phones of their choice, and one to each single phone. The agents themselves use {@link ussoi.mcp.McpEndpoint}. */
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
        routes.secured("/api/admin/mcp/create-shared", Role.ADMIN, this::createShared);
        routes.secured("/api/admin/mcp/update-shared", Role.ADMIN, this::updateShared);
        routes.secured("/api/admin/mcp/delete-shared", Role.ADMIN, this::deleteShared);
    }

    private CompletableFuture<ApiResponse> list() {
        return links.shared().thenCombine(links.all(), (shared, all) -> {
            ObjectNode result = ApiResponse.object();
            result.putNull("shared");
            shared.ifPresent(link -> {
                ArrayNode ids = describe(result.putObject("shared"), link).putArray("deviceIds");
                link.phones().forEach(phone -> ids.add(phone.deviceId()));
            });
            ArrayNode single = result.putArray("links");
            for (McpStore.Link link : all) {
                McpStore.Phone phone = link.phones().getFirst();
                describe(single.addObject().put("deviceId", phone.deviceId()).put("name", phone.name()), link);
            }
            return ApiResponse.of(result);
        });
    }

    private static ObjectNode describe(ObjectNode out, McpStore.Link link) {
        return out.put("token", link.token()).put("userId", link.userId()).put("enabled", link.enabled())
                .put("canControl", link.rights().control())
                .put("canTakePictures", link.rights().pictures()).put("canReadFiles", link.rights().files())
                .put("canUseShell", link.rights().shell()).put("lastUsedAt", link.lastUsedAt());
    }

    private CompletableFuture<ApiResponse> createShared(ApiRequest request) {
        List<String> phones = phones(request);
        Rights rights = rights(request);
        return links.addShared(phones, request.session().userId(), rights).thenApply(added -> {
            if (!added) throw new ApiException(409, "There is an MCP link for several phones already.");
            return done(request, null, "added an MCP link for " + phones.size() + " phones" + access(true, rights));
        });
    }

    private CompletableFuture<ApiResponse> updateShared(ApiRequest request) {
        List<String> phones = phones(request);
        boolean enabled = flag(request, "enabled");
        Rights rights = rights(request);
        return links.updateShared(phones, enabled, rights).thenApply(changed -> {
            if (!changed) throw new ApiException(404, "There is no MCP link for several phones.");
            return done(request, null, "changed the MCP link for " + phones.size() + " phones" + access(enabled, rights));
        });
    }

    private CompletableFuture<ApiResponse> deleteShared(ApiRequest request) {
        return links.removeShared().thenApply(removed -> {
            if (!removed) throw new ApiException(404, "There is no MCP link for several phones.");
            return done(request, null, "removed the MCP link for several phones");
        });
    }

    /** The ids in the field {@code deviceIds}. It may be empty. */
    private static List<String> phones(ApiRequest request) {
        JsonNode ids = request.body().path("deviceIds");
        List<String> result = new ArrayList<>();
        for (JsonNode id : ids) {
            if (!id.isTextual()) throw new ApiException(400, "\"deviceIds\" is not valid.");
            result.add(id.textValue());
        }
        if (!ids.isArray()) throw new ApiException(400, "\"deviceIds\" is missing.");
        return result;
    }

    private CompletableFuture<ApiResponse> create(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        Rights rights = rights(request);
        return links.add(deviceId, request.session().userId(), rights).thenApply(added -> {
            if (!added) throw new ApiException(409, "This phone has an MCP link already, or it was removed.");
            return done(request, deviceId, "added an MCP link" + access(true, rights));
        });
    }

    private CompletableFuture<ApiResponse> update(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        boolean enabled = flag(request, "enabled");
        Rights rights = rights(request);
        return links.update(deviceId, enabled, rights).thenApply(changed -> {
            if (!changed) throw new ApiException(404, "This phone has no MCP link.");
            return done(request, deviceId, "changed the MCP link" + access(enabled, rights));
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

    private static String access(boolean enabled, Rights rights) {
        if (!enabled) return ": off";
        List<String> may = new ArrayList<>();
        if (rights.control()) may.add("control");
        if (rights.pictures()) may.add("take pictures");
        if (rights.files()) may.add("read files");
        if (rights.shell()) may.add("use the shell");
        return may.isEmpty() ? ": may only look" : ": may " + String.join(", ", may);
    }

    /** The rights that were added later may be missing, and then are not given. */
    private static Rights rights(ApiRequest request) {
        return new Rights(flag(request, "canControl"), request.body().path("canTakePictures").asBoolean(),
                request.body().path("canReadFiles").asBoolean(), request.body().path("canUseShell").asBoolean());
    }

    private static boolean flag(ApiRequest request, String field) {
        if (!request.body().path(field).isBoolean()) throw new ApiException(400, "\"" + field + "\" is missing.");
        return request.body().get(field).booleanValue();
    }
}
