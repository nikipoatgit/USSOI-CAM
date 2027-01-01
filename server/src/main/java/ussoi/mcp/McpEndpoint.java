package ussoi.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Version;
import ussoi.auth.RateLimiter;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.http.ApiResponse;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The Model Context Protocol over HTTP ("Streamable HTTP") at {@code POST /mcp/<token>}. It offers tools only, keeps no
 * sessions and answers every request with one JSON message. The token is the login, so never log the path.
 *
 * <p>The versions of 2026-07-28 and later work without {@code initialize}. Their clients fall back to the older way when
 * they get a 400 that is not one of the new errors, which is why an unknown version gets exactly that.
 */
public final class McpEndpoint {
    /** Newest first. */
    private static final List<String> VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int UNKNOWN_METHOD = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int INTERNAL_ERROR = -32603;
    /** Requests of one link in a minute. An agent in a loop must not keep the phone busy. */
    private static final int MAX_REQUESTS = 120;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger("ussoi.Mcp");

    private final McpStore links;
    private final PhoneTools tools;
    private final EventLog events;
    private final RateLimiter limit = new RateLimiter(MAX_REQUESTS, 60_000, System::currentTimeMillis);

    public McpEndpoint(McpStore links, PhoneTools tools, EventLog events) {
        this.links = links;
        this.tools = tools;
        this.events = events;
    }

    /**
     * Handles one message of an agent. May be called from any thread.
     *
     * @param token from the path
     * @param version the header MCP-Protocol-Version, or null
     * @return never fails. Status 202 means an empty answer
     */
    public CompletableFuture<ApiResponse> handle(String token, String version, String body) {
        return links.use(token).thenCompose(link -> {
            if (link.isEmpty()) {
                return answer(ApiResponse.error(404, "This MCP link does not exist or is off. Ask an admin of the server."));
            }
            if (!limit.tryAcquire(link.get().deviceId())) {
                return answer(ApiResponse.error(429, "Too many requests. Wait a minute."));
            }
            return message(link.get(), version, body);
        }).exceptionally(e -> {
            log.error("request failed", e);
            return error(500, null, INTERNAL_ERROR, "The server had an internal error.");
        });
    }

    private CompletableFuture<ApiResponse> message(McpStore.Link link, String version, String body) {
        JsonNode message;
        try {
            message = JSON.readTree(body);
        } catch (JsonProcessingException e) {
            return answer(error(400, null, PARSE_ERROR, "The request is not valid JSON."));
        }
        JsonNode id = message.get("id");
        String method = message.path("method").asText();
        if (!message.isObject() || (method.isEmpty() && !message.has("result") && !message.has("error"))) {
            return answer(error(400, null, INVALID_REQUEST, "Send one JSON-RPC message."));
        }
        if (id == null || method.isEmpty()) return answer(new ApiResponse(202, ApiResponse.object(), null));
        if (!id.isTextual() && !id.isIntegralNumber()) return answer(error(400, null, INVALID_REQUEST, "The id is not valid."));
        JsonNode params = message.path("params");
        if (method.equals("initialize")) return answer(result(id, initialize(link, params)));
        if (version != null && !VERSIONS.contains(version)) {
            return answer(error(400, id, INVALID_REQUEST, "Use one of these protocol versions: " + String.join(", ", VERSIONS)));
        }
        return switch (method) {
            case "ping" -> answer(result(id, ApiResponse.object()));
            case "tools/list" -> answer(result(id, ApiResponse.object().set("tools", tools.list(link.canControl()))));
            case "tools/call" -> call(link, id, params);
            default -> answer(error(200, id, UNKNOWN_METHOD, "This server does not know that method."));
        };
    }

    private ObjectNode initialize(McpStore.Link link, JsonNode params) {
        String wanted = params.path("protocolVersion").asText();
        events.add(EventLog.Level.INFO, "mcp", "connected an AI agent", link.deviceId(), PhoneTools.actor(link), null);
        ObjectNode result = ApiResponse.object().put("protocolVersion", VERSIONS.contains(wanted) ? wanted : VERSIONS.getFirst());
        result.putObject("capabilities").putObject("tools");
        result.putObject("serverInfo").put("name", "ussoi").put("title", "USSOI").put("version", Version.SERVER);
        return result.put("instructions", "These tools are for one Android phone, named \"" + link.deviceName()
                + "\", which a USSOI server reaches remotely. Call get_status first: the phone can be offline."
                + (link.canControl() ? "" : " You may look but not control it."));
    }

    private CompletableFuture<ApiResponse> call(McpStore.Link link, JsonNode id, JsonNode params) {
        String name = params.path("name").asText();
        if (!tools.has(name, link.canControl())) return answer(error(200, id, INVALID_PARAMS, "There is no such tool."));
        return tools.call(link, name, params.path("arguments")).handle((text, e) -> {
            Throwable cause = e != null && e.getCause() != null ? e.getCause() : e;
            if (cause != null && !(cause instanceof PhoneTools.Failure)) log.error("{} failed", name, cause);
            ObjectNode result = ApiResponse.object().put("isError", cause != null);
            result.putArray("content").addObject().put("type", "text").put("text", cause == null ? text
                    : cause instanceof PhoneTools.Failure ? cause.getMessage() : "The server had an internal error.");
            return result(id, result);
        });
    }

    private static CompletableFuture<ApiResponse> answer(ApiResponse response) {
        return CompletableFuture.completedFuture(response);
    }

    private static ApiResponse result(JsonNode id, JsonNode result) {
        ObjectNode message = ApiResponse.object().put("jsonrpc", "2.0");
        message.set("id", id);
        message.set("result", result);
        return ApiResponse.of(message);
    }

    /** @param id null if the request had none that can be used */
    private static ApiResponse error(int status, JsonNode id, int code, String text) {
        ObjectNode message = ApiResponse.object().put("jsonrpc", "2.0");
        message.set("id", id);
        message.putObject("error").put("code", code).put("message", text);
        return new ApiResponse(status, message, null);
    }
}
