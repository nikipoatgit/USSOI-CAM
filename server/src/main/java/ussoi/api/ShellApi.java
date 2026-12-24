package ussoi.api;

import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.device.Devices;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.relay.Relays;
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
    private final Devices devices;
    private final Relays<Shell> shells;
    private final SealedRequests sealed;

    public ShellApi(PasswordCheck check, Devices devices, Relays<Shell> shells, SealedRequests sealed) {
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
    private CompletableFuture<Reply> open(Call call) {
        return check.phone(call, "a shell").thenCompose(device -> {
            String id = Tokens.random(24);
            Request request = Request.newBuilder().setOpenShell(OpenShell.newBuilder().setShellId(id)).build();
            return devices.session(device).ask(request, call.session().userId(),
                    () -> shells.open(id, device.deviceId(), call.session())).thenApply(problem -> {
                if (problem.isPresent()) {
                    shells.cancel(id);
                    throw new ApiException(409, problem.get());
                }
                return Reply.of(Reply.object().put("shellId", id));
            });
        });
    }
}
