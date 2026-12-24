package ussoi.api;

import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.device.DeviceRegistry;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.relay.RelayRegistry;
import ussoi.shell.Shell;
import ussoi.v1.OpenShell;
import ussoi.v1.Request;

import java.util.concurrent.CompletableFuture;

/**
 * Opens a remote shell on a phone, for admins only. It only prepares: the browser and the phone then open sockets with
 * the id from the answer, which {@link Shell} joins.
 */
public final class ShellApi {
    private static final String OPEN = "/api/admin/shell/open";

    private final PasswordCheck check;
    private final DeviceRegistry devices;
    private final RelayRegistry<Shell> shells;
    private final SealedRequests sealed;

    public ShellApi(PasswordCheck check, DeviceRegistry devices, RelayRegistry<Shell> shells, SealedRequests sealed) {
        this.check = check;
        this.devices = devices;
        this.shells = shells;
        this.sealed = sealed;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
    }

    /**
     * Checks the password and asks the phone. Answers with the id once the phone is ready, else 409 with the reason.
     */
    private CompletableFuture<ApiResponse> open(ApiRequest request) {
        return check.verifyAndFindPhone(request, "a shell").thenCompose(device -> {
            String id = Tokens.random(24);
            Request command = Request.newBuilder().setOpenShell(OpenShell.newBuilder().setShellId(id)).build();
            return devices.session(device).sendRequest(command, request.session().userId(),
                    () -> shells.open(id, device.deviceId(), request.session())).thenApply(problem -> {
                if (problem.isPresent()) {
                    shells.cancel(id);
                    throw new ApiException(409, problem.get());
                }
                return ApiResponse.of(ApiResponse.object().put("shellId", id));
            });
        });
    }
}
