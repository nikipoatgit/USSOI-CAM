package ussoi.http;

import com.fasterxml.jackson.databind.JsonNode;
import ussoi.Text;
import ussoi.db.UserStore.Session;

/** One API request. session is null on public routes. */
public record Call(JsonNode body, Session session, Client client) {
    /** The longest id or name of a user, room or device. */
    public static final int MAX_NAME = 64;

    /** A required text field without surrounding spaces. */
    public String text(String field, int maxLength) {
        String value = raw(field, maxLength).strip();
        if (value.isEmpty() || !value.equals(Text.clean(value, maxLength))) {
            throw new ApiException(400, "\"" + field + "\" is missing or not valid.");
        }
        return value;
    }

    /** A required field exactly as typed, for passwords. */
    public String raw(String field, int maxLength) {
        JsonNode node = body.get(field);
        if (node == null || !node.isTextual() || node.textValue().isEmpty()) {
            throw new ApiException(400, "\"" + field + "\" is missing.");
        }
        if (node.textValue().length() > maxLength) {
            throw new ApiException(400, "\"" + field + "\" is longer than " + maxLength + " characters.");
        }
        return node.textValue();
    }
}
