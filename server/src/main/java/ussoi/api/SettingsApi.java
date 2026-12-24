package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.SettingsStore;
import ussoi.db.SettingsStore.Logs;
import ussoi.db.SettingsStore.Turn;
import ussoi.db.TelemetryLog;
import ussoi.device.Devices;
import ussoi.device.IceServers;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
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
    private static final String ADD_TURN = "/api/admin/settings/turn/add";
    private static final int MAX_KEEP_DAYS = 365;
    /** Browsers get slow with more. */
    private static final int MAX_TURN_SERVERS = 5;
    private static final int MAX_ADDRESSES = 10;
    private static final int MAX_TURN_NAME = 32;
    /** Names of other entries in the same menu. */
    private static final List<String> RESERVED_NAMES = List.of(IceServers.CONFIG_NAME, "Automatic", "None");
    /** One wrong address would make browsers and phones refuse every stream, so it is checked here. */
    private static final Pattern SERVER_URL = Pattern.compile(
            "(?:stuns?|turns?):(?:\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\\d{1,5}))?(?:\\?transport=(?:udp|tcp))?");

    private final SettingsStore settings;
    private final IceServers ice;
    private final Devices devices;
    private final EventLog events;
    private final TelemetryLog telemetry;
    private final SealedRequests sealed;

    public SettingsApi(SettingsStore settings, IceServers ice, Devices devices, EventLog events, TelemetryLog telemetry,
                       SealedRequests sealed) {
        this.settings = settings;
        this.ice = ice;
        this.devices = devices;
        this.events = events;
        this.telemetry = telemetry;
        this.sealed = sealed;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/settings", Role.ADMIN, this::show);
        routes.secured("/api/admin/settings/logs", Role.ADMIN, this::setLogs);
        routes.secured(ADD_TURN, Role.ADMIN, sealed.opened(ADD_TURN, this::addTurn));
        routes.secured("/api/admin/settings/turn/remove", Role.ADMIN, this::removeTurn);
    }

    /** Answers with the settings. Credentials stay on the server, and a user name is part of them. */
    private CompletableFuture<Reply> show(Call call) {
        return settings.turnServers().thenApply(added -> {
            Logs logs = settings.logs();
            ObjectNode result = Reply.object().put("logTelemetry", logs.telemetry()).put("keepDays", logs.keepDays());
            ArrayNode turn = result.putArray("turnServers");
            if (!ice.turnUrlsOfConfig().isEmpty()) {
                ice.turnUrlsOfConfig().forEach(turn.addObject().putNull("id").put("name", IceServers.CONFIG_NAME)
                        .put("sharedSecret", true).putArray("urls")::add);
            }
            for (Turn t : added) {
                t.urls().forEach(turn.addObject().put("id", t.id()).put("name", t.name())
                        .put("sharedSecret", t.username().isEmpty()).putArray("urls")::add);
            }
            return Reply.of(result);
        });
    }

    /** Changes the log settings and deletes logs that are too old by them. */
    private CompletableFuture<Reply> setLogs(Call call) {
        JsonNode on = call.body().path("logTelemetry");
        JsonNode days = call.body().path("keepDays");
        if (!on.isBoolean() || !days.isInt() || days.intValue() < 1 || days.intValue() > MAX_KEEP_DAYS) {
            throw new ApiException(400, "Logs can be kept for 1 to " + MAX_KEEP_DAYS + " days.");
        }
        Logs wanted = new Logs(on.booleanValue(), days.intValue());
        return settings.setLogs(wanted).thenApply(done -> {
            record(call, "telemetry log " + (wanted.telemetry() ? "on" : "off") + ", logs kept for " + wanted.keepDays() + " days");
            events.prune();
            telemetry.prune();
            return Reply.ok();
        });
    }

    /**
     * Adds TURN servers, all or none. Several at once, because one answer of a provider can hold servers with different
     * logins.
     */
    private CompletableFuture<Reply> addTurn(Call call) {
        JsonNode given = call.body().path("servers");
        if (!given.isArray() || given.isEmpty() || given.size() > MAX_TURN_SERVERS) throw tooMany();
        List<Turn> servers = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode node : given) {
            Turn server = server(new Call(node, call.session(), call.client()));
            if (RESERVED_NAMES.stream().anyMatch(server.name()::equalsIgnoreCase)
                    || !names.add(server.name().toLowerCase(Locale.ROOT))) throw nameTaken();
            servers.add(server);
        }
        return settings.addTurnServers(servers, MAX_TURN_SERVERS).thenCompose(result -> switch (result) {
            case NAME_TAKEN -> throw nameTaken();
            case TOO_MANY -> throw tooMany();
            case DONE -> {
                for (Turn server : servers) record(call, "added TURN server " + server.name());
                yield apply();
            }
        });
    }

    /**
     * Reads one server. With STUN addresses only, a login is ignored. An empty user name means that the password is a
     * coturn shared secret.
     */
    private static Turn server(Call fields) {
        String name = fields.text("name", MAX_TURN_NAME);
        Turn stun = new Turn(0, name, urls(fields.body().path("urls")), "", "");
        if (stun.stunOnly()) return stun;
        String username = fields.body().path("username").asText("").strip();
        if (!username.equals(Text.clean(username, 512))) throw new ApiException(400, "The user name is not valid.");
        return new Turn(0, name, stun.urls(), username, fields.raw("password", 512));
    }

    private static ApiException tooMany() {
        return new ApiException(409, "There can be at most " + MAX_TURN_SERVERS + " TURN servers.");
    }

    private static ApiException nameTaken() {
        return new ApiException(409, "There is already a TURN server with this name.");
    }

    private CompletableFuture<Reply> removeTurn(Call call) {
        return settings.removeTurnServer(call.body().path("id").asLong()).thenCompose(removed -> {
            if (removed.isEmpty()) throw new ApiException(404, "There is no such TURN server.");
            record(call, "removed TURN server " + removed.get());
            return apply();
        });
    }

    /** Puts a changed list into use. Browsers get the new list now. Streams that run keep their path. */
    private CompletableFuture<Reply> apply() {
        return settings.turnServers().thenApply(all -> {
            ice.setAdded(all);
            devices.turnServersChanged();
            return Reply.ok();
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

    private void record(Call call, String what) {
        log.info("admin {} {}", call.session().userId(), what);
        events.add(EventLog.Level.INFO, "admin", what, null, call.session().userId(), null);
    }
}
