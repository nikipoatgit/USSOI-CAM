package ussoi.http;

import com.fasterxml.jackson.databind.JsonNode;
import ussoi.TextUtils;
import ussoi.db.UserStore.Session;

/**
 * One API request, made by {@link Routes} for a handler. The methods read fields of the body and end the request with a
 * 400 if one is not valid.
 *
 * @param body the JSON of the request, an empty object if there was none; for an encrypted request its decrypted fields
 * @param session the login, or {@code null} on public routes
 * @param client who is calling
 */
public record ApiRequest(JsonNode body, Session session, ClientInfo client) {
    /** The longest id or name of a user, room or device. */
    public static final int MAX_NAME = 64;

    /**
     * A required text field without surrounding spaces. Control characters inside it are refused.
     *
     * @param maxLength in characters
     * @throws ApiException 400 if it is missing, empty, too long or not valid
     */
    public String text(String field, int maxLength) {
        String value = raw(field, maxLength).strip();
        if (value.isEmpty() || !value.equals(TextUtils.clean(value, maxLength))) {
            throw new ApiException(400, "\"" + field + "\" is missing or not valid.");
        }
        return value;
    }

    /**
     * A required field exactly as typed, for passwords.
     *
     * @param maxLength in characters
     * @throws ApiException 400 if it is missing, empty, too long or not text
     */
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
