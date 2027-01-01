package ussoi.api;

import ussoi.auth.FrameCipher;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.browse.BrowseGrantRegistry;
import ussoi.browse.BrowseSession;
import ussoi.browse.DownloadRegistry;
import ussoi.db.EventLog;
import ussoi.db.SavedDataStore;
import ussoi.device.DeviceRegistry;
import ussoi.device.DeviceSession;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.relay.RelayRegistry;
import ussoi.v1.OpenDownload;
import ussoi.v1.Request;

import java.util.Base64;
import java.util.concurrent.CompletableFuture;

/**
 * Opens the files, messages, calls, notifications and contacts of a phone, and starts downloads. For admins only.
 * It only prepares: the browser and the phone then open sockets with the id from the answer, see proto/README.md.
 * Reading what is saved is in {@link SavedDataApi}.
 */
public final class BrowseApi {
    private static final String OPEN = "/api/admin/browse/open";
    /** Longer than any path Android allows. */
    static final int MAX_PATH = 4096;

    private final PasswordCheck check;
    private final DeviceRegistry devices;
    private final BrowseGrantRegistry grants;
    private final RelayRegistry<BrowseSession> browseSessions;
    private final DownloadRegistry downloads;
    private final SealedRequests sealed;
    private final SavedDataApi savedData;

    public BrowseApi(PasswordCheck check, DeviceRegistry devices, BrowseGrantRegistry grants, SavedDataStore saved,
                     RelayRegistry<BrowseSession> browseSessions, DownloadRegistry downloads, EventLog events,
                     SealedRequests sealed) {
        this.check = check;
        this.devices = devices;
        this.grants = grants;
        this.browseSessions = browseSessions;
        this.downloads = downloads;
        this.sealed = sealed;
        savedData = new SavedDataApi(grants, saved, browseSessions, events);
    }

    /** Adds the paths of this class and of {@link SavedDataApi} to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
        routes.secured("/api/admin/browse/start-download", Role.ADMIN, this::startDownload);
        savedData.register(routes);
    }

    /**
     * Checks the password and asks the phone to open the browsing. Without the phone the answer has a problem beside
     * the id, which then is good for what is saved. The browser sends the key for all that it gets.
     */
    private CompletableFuture<ApiResponse> open(ApiRequest request) {
        byte[] browserKey = key(request);
        return check.verifyAndFindPhone(request, "the data of a phone").thenCompose(device -> {
            String id = Tokens.random(24);
            grants.open(id, device.deviceId(), request.session(), browserKey);
            return devices.session(device).openBrowseSession(id, request.session().userId(), phoneKey -> {
                grants.usePhoneKey(id, phoneKey);
                browseSessions.open(id, device.deviceId(), request.session());
            }).thenApply(problem -> {
                if (problem.isPresent()) browseSessions.cancel(id);
                return ApiResponse.of(ApiResponse.object().put("browseSessionId", id)
                        .put("unavailableReason", problem.orElse(null)));
            });
        });
    }

    private static byte[] key(ApiRequest request) {
        try {
            byte[] key = Base64.getDecoder().decode(request.body().path("key").asText());
            if (key.length == FrameCipher.KEY_BYTES) return key;
        } catch (IllegalArgumentException e) {
            // the same answer as for a wrong length
        }
        throw new ApiException(400, "This page is out of date. Reload it.");
    }

    /**
     * Asks the phone to send a file or folder and answers with the id to fetch it with. The password was given when the
     * browsing was opened, and only the login that did so gets this far.
     */
    private CompletableFuture<ApiResponse> startDownload(ApiRequest request) {
        String browseSessionId = request.text("browseSessionId", ApiRequest.MAX_NAME);
        String path = request.raw("path", MAX_PATH);
        String deviceId = browseSessions.ofLogin(browseSessionId, request.session().tokenHash())
                .map(BrowseSession::deviceId)
                .orElseThrow(() -> new ApiException(404, "The connection to the phone has ended. Open it again."));
        DeviceSession phone = devices.find(deviceId).orElseThrow(() -> new ApiException(404, "There is no such phone."));
        if (downloads.full()) throw new ApiException(503, "Too many downloads are running. Wait until one has ended.");
        String id = Tokens.random(24);
        Request command = Request.newBuilder()
                .setOpenDownload(OpenDownload.newBuilder().setDownloadId(id).setPath(path)).build();
        return phone.sendRequest(command, request.session().userId(),
                () -> downloads.open(id, deviceId, request.session())).thenApply(problem -> {
            if (problem.isPresent()) {
                downloads.cancel(id);
                throw new ApiException(409, problem.get());
            }
            downloads.ready(id);
            return ApiResponse.of(ApiResponse.object().put("downloadId", id));
        });
    }
}
