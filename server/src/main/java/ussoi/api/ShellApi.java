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

/** Opens a remote shell on a phone. */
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

    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
    }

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
