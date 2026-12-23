package ussoi.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** A JSON answer, with an optional Set-Cookie value. */
public record Reply(int status, JsonNode body, String cookie) {
    static final ObjectMapper JSON = new ObjectMapper();

    public static Reply of(JsonNode body) {
        return new Reply(200, body, null);
    }

    public static Reply ok() {
        return of(object().put("ok", true));
    }

    public static Reply error(int status, String message) {
        return new Reply(status, object().put("error", message), null);
    }

    public Reply withCookie(String value) {
        return new Reply(status, body, value);
    }

    public static ObjectNode object() {
        return JSON.createObjectNode();
    }

    public static ArrayNode array() {
        return JSON.createArrayNode();
    }
}
