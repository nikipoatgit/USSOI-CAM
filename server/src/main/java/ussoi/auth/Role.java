package ussoi.auth;

import java.util.Locale;
import java.util.Optional;

/** What a user may do. Ordered from least to most allowed; each role includes the ones before it. */
public enum Role {
    VIEWER(ussoi.v1.Role.ROLE_VIEWER),
    OPERATOR(ussoi.v1.Role.ROLE_OPERATOR),
    ADMIN(ussoi.v1.Role.ROLE_ADMIN);

    private final ussoi.v1.Role proto;

    Role(ussoi.v1.Role proto) {
        this.proto = proto;
    }

    public boolean atLeast(Role other) {
        return compareTo(other) >= 0;
    }

    /** The same role in the messages of proto/. */
    public ussoi.v1.Role proto() {
        return proto;
    }

    /** The spelling used in JSON and in the database. */
    public String json() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Reads the spelling of {@link #json}. Upper and lower case are the same.
     *
     * @return empty if there is no such role
     */
    public static Optional<Role> parse(String text) {
        for (Role role : values()) {
            if (role.name().equalsIgnoreCase(text)) return Optional.of(role);
        }
        return Optional.empty();
    }
}
