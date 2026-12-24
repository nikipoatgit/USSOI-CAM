package ussoi.api;

import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.browse.Browse;
import ussoi.browse.Downloads;
import ussoi.browse.Visits;
import ussoi.db.EventLog;
import ussoi.db.PhoneData;
import ussoi.device.DeviceSession;
import ussoi.device.Devices;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.relay.Relays;
import ussoi.v1.OpenBrowse;
import ussoi.v1.OpenDownload;
import ussoi.v1.Request;

import java.util.concurrent.CompletableFuture;

/**
 * Opens the files, messages, notifications and contacts of a phone, and starts downloads. For admins only.
 * It only prepares: the browser and the phone then open sockets with the id from the answer, see proto/README.md.
 * Reading what is saved is in {@link SavedDataApi}.
 */
public final class BrowseApi {
    private static final String OPEN = "/api/admin/browse/open";
    /** Longer than any path Android allows. */
    static final int MAX_PATH = 4096;

    private final PasswordCheck check;
    private final Devices devices;
    private final Visits visits;
    private final Relays<Browse> browses;
    private final Downloads downloads;
    private final SealedRequests sealed;
    private final SavedDataApi savedData;

    public BrowseApi(PasswordCheck check, Devices devices, Visits visits, PhoneData saved, Relays<Browse> browses,
                     Downloads downloads, EventLog events, SealedRequests sealed) {
        this.check = check;
        this.devices = devices;
        this.visits = visits;
        this.browses = browses;
        this.downloads = downloads;
        this.sealed = sealed;
        savedData = new SavedDataApi(visits, saved, browses, events);
    }

    /** Adds the paths of this class and of {@link SavedDataApi} to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
        routes.secured("/api/admin/browse/download", Role.ADMIN, this::download);
        savedData.register(routes);
    }

    /**
     * Checks the password and asks the phone to open the browsing. Without the phone the answer has a problem beside
     * the id, which then is good for what is saved.
     */
    private CompletableFuture<Reply> open(Call call) {
        return check.phone(call, "the data of a phone").thenCompose(device -> {
            String id = Tokens.random(24);
            visits.open(id, device.deviceId(), call.session());
            Request request = Request.newBuilder().setOpenBrowse(OpenBrowse.newBuilder().setBrowseId(id)).build();
            return devices.session(device).ask(request, call.session().userId(),
                    () -> browses.open(id, device.deviceId(), call.session())).thenApply(problem -> {
                if (problem.isPresent()) browses.cancel(id);
                return Reply.of(Reply.object().put("browseId", id).put("problem", problem.orElse(null)));
            });
        });
    }

    /**
     * Asks the phone to send a file or folder and answers with the id to fetch it with. The password was given when the
     * browsing was opened, and only the login that did so gets this far.
     */
    private CompletableFuture<Reply> download(Call call) {
        String browseId = call.text("browseId", Call.MAX_NAME);
        String path = call.raw("path", MAX_PATH);
        String deviceId = browses.ofLogin(browseId, call.session().tokenHash()).map(Browse::deviceId)
                .orElseThrow(() -> new ApiException(404, "The connection to the phone has ended. Open it again."));
        DeviceSession phone = devices.find(deviceId).orElseThrow(() -> new ApiException(404, "There is no such phone."));
        if (downloads.full()) throw new ApiException(503, "Too many downloads are running. Wait until one has ended.");
        String id = Tokens.random(24);
        Request request = Request.newBuilder()
                .setOpenDownload(OpenDownload.newBuilder().setDownloadId(id).setPath(path)).build();
        return phone.ask(request, call.session().userId(), () -> downloads.open(id, deviceId, call.session())).thenApply(problem -> {
            if (problem.isPresent()) {
                downloads.cancel(id);
                throw new ApiException(409, problem.get());
            }
            downloads.ready(id);
            return Reply.of(Reply.object().put("downloadId", id));
        });
    }
}
