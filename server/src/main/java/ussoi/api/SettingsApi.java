package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.SettingsStore;
import ussoi.db.SettingsStore.LogSettings;
import ussoi.db.SettingsStore.TurnServerConfig;
import ussoi.db.TelemetryLog;
import ussoi.device.DeviceRegistry;
import ussoi.device.IceServerProvider;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What admins can change while the server runs: the logs and the TURN servers. It counts for all phones, at once. */
public final class SettingsApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");
    private static final String CREATE_TURN = "/api/admin/turn-servers/create";
    private static final int MAX_RETENTION_DAYS = 365;
    /** Browsers get slow with more. */
    private static final int MAX_TURN_SERVERS = 5;
    private static final int MAX_ADDRESSES = 10;
    private static final int MAX_TURN_NAME = 32;
    /** Names of other entries in the same menu. */
    private static final List<String> RESERVED_NAMES = List.of(IceServerProvider.CONFIG_NAME, "Automatic", "None");
    /** One wrong address would make browsers and phones refuse every stream, so it is checked here. */
    private static final Pattern SERVER_URL = Pattern.compile(
            "(?:stuns?|turns?):(?:\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\\d{1,5}))?(?:\\?transport=(?:udp|tcp))?");

    private final SettingsStore settings;
    private final IceServerProvider ice;
    private final DeviceRegistry devices;
    private final EventLog events;
    private final TelemetryLog telemetry;
    private final SealedRequests sealed;

    public SettingsApi(SettingsStore settings, IceServerProvider ice, DeviceRegistry devices, EventLog events,
                       TelemetryLog telemetry, SealedRequests sealed) {
        this.settings = settings;
        this.ice = ice;
        this.devices = devices;
        this.events = events;
        this.telemetry = telemetry;
        this.sealed = sealed;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/settings/get", Role.ADMIN, this::show);
        routes.secured("/api/admin/settings/update-logging", Role.ADMIN, this::setLogSettings);
        routes.secured(CREATE_TURN, Role.ADMIN, sealed.opened(CREATE_TURN, this::createTurnServers));
        routes.secured("/api/admin/turn-servers/delete", Role.ADMIN, this::deleteTurnServer);
    }

    /** Answers with the settings. Credentials stay on the server, and a user name is part of them. */
    private CompletableFuture<ApiResponse> show(ApiRequest request) {
        return settings.turnServers().thenApply(added -> {
            LogSettings logs = settings.logSettings();
            ObjectNode result = ApiResponse.object().put("telemetryEnabled", logs.telemetryEnabled())
                    .put("retentionDays", logs.retentionDays());
            ArrayNode turn = result.putArray("turnServers");
            if (!ice.turnUrlsOfConfig().isEmpty()) {
                ice.turnUrlsOfConfig().forEach(turn.addObject().putNull("id").put("name", IceServerProvider.CONFIG_NAME)
                        .put("sharedSecret", true).putArray("urls")::add);
            }
            for (TurnServerConfig t : added) {
                t.urls().forEach(turn.addObject().put("id", t.id()).put("name", t.name())
                        .put("sharedSecret", t.username().isEmpty()).putArray("urls")::add);
            }
            return ApiResponse.of(result);
        });
    }

    /** Changes the log settings and deletes logs that are too old by them. */
    private CompletableFuture<ApiResponse> setLogSettings(ApiRequest request) {
        JsonNode on = request.body().path("telemetryEnabled");
        JsonNode days = request.body().path("retentionDays");
        if (!on.isBoolean() || !days.isInt() || days.intValue() < 1 || days.intValue() > MAX_RETENTION_DAYS) {
            throw new ApiException(400, "Logs can be kept for 1 to " + MAX_RETENTION_DAYS + " days.");
        }
        LogSettings wanted = new LogSettings(on.booleanValue(), days.intValue());
        return settings.setLogSettings(wanted).thenApply(done -> {
            record(request, "telemetry log " + (wanted.telemetryEnabled() ? "on" : "off") + ", logs kept for "
                    + wanted.retentionDays() + " days");
            events.prune();
            telemetry.prune();
            return ApiResponse.ok();
        });
    }

    /**
     * Adds TURN servers, all or none. Several at once, because one answer of a provider can hold servers with different
     * logins.
     */
    private CompletableFuture<ApiResponse> createTurnServers(ApiRequest request) {
        JsonNode given = request.body().path("servers");
        if (!given.isArray() || given.isEmpty() || given.size() > MAX_TURN_SERVERS) throw tooMany();
        List<TurnServerConfig> servers = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode node : given) {
            TurnServerConfig server = server(new ApiRequest(node, request.session(), request.client()));
            if (RESERVED_NAMES.stream().anyMatch(server.name()::equalsIgnoreCase)
                    || !names.add(server.name().toLowerCase(Locale.ROOT))) throw nameTaken();
            servers.add(server);
        }
        return settings.addTurnServers(servers, MAX_TURN_SERVERS).thenCompose(result -> switch (result) {
            case NAME_TAKEN -> throw nameTaken();
            case TOO_MANY -> throw tooMany();
            case DONE -> {
                for (TurnServerConfig server : servers) record(request, "added TURN server " + server.name());
                yield apply();
            }
        });
    }

    /**
     * Reads one server. With STUN addresses only, a login is ignored. An empty user name means that the password is a
     * coturn shared secret.
     */
    private static TurnServerConfig server(ApiRequest fields) {
        String name = fields.text("name", MAX_TURN_NAME);
        TurnServerConfig stun = new TurnServerConfig(0, name, urls(fields.body().path("urls")), "", "");
        if (stun.stunOnly()) return stun;
        String username = fields.body().path("username").asText("").strip();
        if (!username.equals(TextUtils.clean(username, 512))) {
            throw new ApiException(400, "The user name is not valid.");
        }
        return new TurnServerConfig(0, name, stun.urls(), username, fields.raw("password", 512));
    }

    private static ApiException tooMany() {
        return new ApiException(409, "There can be at most " + MAX_TURN_SERVERS + " TURN servers.");
    }

    private static ApiException nameTaken() {
        return new ApiException(409, "There is already a TURN server with this name.");
    }

    private CompletableFuture<ApiResponse> deleteTurnServer(ApiRequest request) {
        return settings.removeTurnServer(request.body().path("id").asLong()).thenCompose(removed -> {
            if (removed.isEmpty()) throw new ApiException(404, "There is no such TURN server.");
            record(request, "removed TURN server " + removed.get());
            return apply();
        });
    }

    /** Puts a changed list into use. Browsers get the new list now. Streams that run keep their path. */
    private CompletableFuture<ApiResponse> apply() {
        return settings.turnServers().thenApply(all -> {
            ice.setAdded(all);
            devices.turnServersChanged();
            return ApiResponse.ok();
        });
    }

    /** Reads and checks the addresses of one server. Double ones are left out. */
    private static List<String> urls(JsonNode typed) {
        if (!typed.isArray() || typed.isEmpty() || typed.size() > MAX_ADDRESSES) {
            throw new ApiException(400, "A server needs 1 to " + MAX_ADDRESSES + " addresses.");
        }
        List<String> urls = new ArrayList<>();
        typed.forEach(url -> urls.add(url(url.asText().strip())));
        return urls.stream().distinct().toList();
    }

    /**
     * Checks an address and gives it in its normal form, such as {@code turn:turn.example.com:3478}. Also accepts an
     * address without "turn:", or with slashes after it.
     *
     * @throws ApiException 400 if it is not a STUN or TURN address
     */
    static String url(String typed) {
        if (typed.length() > 255) throw new ApiException(400, "An address is too long.");
        String url = typed.matches("(?i)(stun|turn)s?:.*") ? typed : "turn:" + typed;
        url = url.replaceFirst("(?i)^((?:stun|turn)s?):(//)?", "$1:");
        url = url.substring(0, url.indexOf(':')).toLowerCase(Locale.ROOT) + url.substring(url.indexOf(':'));
        Matcher match = SERVER_URL.matcher(url);
        if (!match.matches() || url.startsWith("stun") && url.contains("?") || match.group(1) != null && (Integer.parseInt(match.group(1)) < 1 || Integer.parseInt(match.group(1)) > 65_535)) {
            throw new ApiException(400, "The address must look like turn.example.com:3478.");
        }
        return url;
    }

    private void record(ApiRequest request, String what) {
        log.info("admin {} {}", request.session().userId(), what);
        events.add(EventLog.Level.INFO, "admin", what, null, request.session().userId(), null);
    }
}
