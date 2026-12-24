package ussoi.api;

import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.browse.Browse;
import ussoi.browse.Downloads;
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

/** Opens the files, messages, notifications and contacts of a phone, and starts downloads. */
public final class BrowseApi {
    private static final String OPEN = "/api/admin/browse/open";
    /** Longer than any path Android allows. */
    private static final int MAX_PATH = 4096;

    private final PasswordCheck check;
    private final Devices devices;
    private final Relays<Browse> browses;
    private final Downloads downloads;
    private final SealedRequests sealed;

    public BrowseApi(PasswordCheck check, Devices devices, Relays<Browse> browses, Downloads downloads, SealedRequests sealed) {
        this.check = check;
        this.devices = devices;
        this.browses = browses;
        this.downloads = downloads;
        this.sealed = sealed;
    }

    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
        routes.secured("/api/admin/browse/download", Role.ADMIN, this::download);
    }

    private CompletableFuture<Reply> open(Call call) {
        return check.phone(call, "the data of a phone").thenCompose(device -> {
            String id = Tokens.random(24);
            Request request = Request.newBuilder().setOpenBrowse(OpenBrowse.newBuilder().setBrowseId(id)).build();
            return devices.session(device).ask(request, call.session().userId(),
                    () -> browses.open(id, device.deviceId(), call.session())).thenApply(problem -> {
                if (problem.isPresent()) {
                    browses.cancel(id);
                    throw new ApiException(409, problem.get());
                }
                return Reply.of(Reply.object().put("browseId", id));
            });
        });
    }

    /** The password was given when the browsing was opened, and only the login that did so gets this far. */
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
