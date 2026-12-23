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

    /** Passwords stay on the server. */
    private CompletableFuture<Reply> show(Call call) {
        return settings.turnServers().thenApply(added -> {
            Logs logs = settings.logs();
            ObjectNode result = Reply.object().put("logTelemetry", logs.telemetry()).put("keepDays", logs.keepDays());
            ArrayNode turn = result.putArray("turnServers");
            for (String url : ice.turnUrlsOfConfig()) turn.addObject().putNull("id").put("url", url);
            for (Turn t : added) turn.addObject().put("id", t.id()).put("url", t.url()).put("username", t.username());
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
        String url = turnUrl(call.text("url", 255));
        String username = call.body().path("username").asText("").strip();
        if (!username.equals(Text.clean(username, 256))) throw new ApiException(400, "The user name is not valid.");
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        return settings.addTurnServer(url, username, password, MAX_TURN_SERVERS).thenCompose(added -> {
            if (!added) throw new ApiException(409, "There can be at most " + MAX_TURN_SERVERS + " TURN servers.");
            record(call, "added TURN server " + url);
            return apply();
        });
    }

    private CompletableFuture<Reply> removeTurn(Call call) {
        return settings.removeTurnServer(call.body().path("id").asLong()).thenCompose(removed -> {
            if (!removed) throw new ApiException(404, "There is no such TURN server.");
            record(call, "removed a TURN server");
            return apply();
        });
    }

    /** Phones and browsers get the new list now. Streams that run keep their path. */
    private CompletableFuture<Reply> apply() {
        return settings.turnServers().thenApply(all -> {
            ice.setAdded(all);
            devices.renewIceServers();
            return Reply.ok();
        });
    }

    /** Also accepts an address without "turn:". */
    static String turnUrl(String typed) {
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
