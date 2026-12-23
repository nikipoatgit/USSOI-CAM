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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What admins can change while the server runs. It counts for all phones, at once. */
public final class SettingsApi {
    private static final Logger log = LoggerFactory.getLogger("Api");
    private static final String ADD_TURN = "/api/admin/settings/turn/add";
    private static final int MAX_KEEP_DAYS = 365;
    /** Browsers get slow with more. */
    private static final int MAX_TURN_SERVERS = 5;
    private static final int MAX_ADDRESSES = 10;
    private static final int MAX_TURN_NAME = 32;
    /** Other entries of the same menu. */
    private static final List<String> RESERVED_NAMES = List.of(IceServers.CONFIG_NAME, "Automatic", "None");
    /** One wrong address would make browsers and phones refuse every stream, so it is checked here. */
    private static final Pattern TURN_URL = Pattern.compile(
            "turns?:(?:\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\\d{1,5}))?(?:\\?transport=(?:udp|tcp))?");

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

    public void register(Routes routes) {
        routes.secured("/api/admin/settings", Role.ADMIN, this::show);
        routes.secured("/api/admin/settings/logs", Role.ADMIN, this::setLogs);
        routes.secured(ADD_TURN, Role.ADMIN, sealed.opened(ADD_TURN, this::addTurn));
        routes.secured("/api/admin/settings/turn/remove", Role.ADMIN, this::removeTurn);
    }

    /** Credentials stay on the server, and a user name is part of them. */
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

    private CompletableFuture<Reply> addTurn(Call call) {
        String name = call.text("name", MAX_TURN_NAME);
        List<String> urls = turnUrls(call.body().path("urls"));
        String username = call.body().path("username").asText("").strip();
        if (!username.equals(Text.clean(username, 256))) throw new ApiException(400, "The user name is not valid.");
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        if (RESERVED_NAMES.stream().anyMatch(name::equalsIgnoreCase)) throw nameTaken();
        return settings.addTurnServer(name, urls, username, password, MAX_TURN_SERVERS).thenCompose(result -> switch (result) {
            case NAME_TAKEN -> throw nameTaken();
            case TOO_MANY -> throw new ApiException(409, "There can be at most " + MAX_TURN_SERVERS + " TURN servers.");
            case DONE -> {
                record(call, "added TURN server " + name);
                yield apply();
            }
        });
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

    /** Browsers get the new list now. Streams that run keep their path. */
    private CompletableFuture<Reply> apply() {
        return settings.turnServers().thenApply(all -> {
            ice.setAdded(all);
            devices.turnServersChanged();
            return Reply.ok();
        });
    }

    private static List<String> turnUrls(JsonNode typed) {
        if (!typed.isArray() || typed.isEmpty() || typed.size() > MAX_ADDRESSES) {
            throw new ApiException(400, "A TURN server needs 1 to " + MAX_ADDRESSES + " addresses.");
        }
        List<String> urls = new ArrayList<>();
        typed.forEach(url -> urls.add(turnUrl(url.asText().strip())));
        return urls.stream().distinct().toList();
    }

    /** Also accepts an address without "turn:". */
    static String turnUrl(String typed) {
        if (typed.length() > 255) throw new ApiException(400, "An address is too long.");
        String url = typed.matches("(?i)turns?:.*") ? typed : "turn:" + typed;
        url = url.replaceFirst("(?i)^(turns?):(//)?", "$1:");
        url = url.substring(0, url.indexOf(':')).toLowerCase(java.util.Locale.ROOT) + url.substring(url.indexOf(':'));
        Matcher match = TURN_URL.matcher(url);
        if (!match.matches() || match.group(1) != null && (Integer.parseInt(match.group(1)) < 1 || Integer.parseInt(match.group(1)) > 65_535)) {
            throw new ApiException(400, "The address must look like turn.example.com:3478.");
        }
        return url;
    }

    private void record(Call call, String what) {
        log.info("admin {} {}", call.session().userId(), what);
        events.add(EventLog.Level.INFO, "admin", what, null, call.session().userId(), null);
    }
}
