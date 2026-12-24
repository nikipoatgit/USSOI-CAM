package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.media.MediaController;

import com.google.protobuf.ByteString;

import java.security.GeneralSecurityException;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.Envelope;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.StartStream;

/** Gives each request to the part that handles it and sends exactly one answer. Control thread only. */
public final class RequestRouter {

    public interface Tunnels {
        void start(String requestId, String tunnelId, Consumer<Response> reply);

        void stop(String requestId, String tunnelId, Consumer<Response> reply);
    }

    public interface Shell {
        void open(String shellId, Consumer<Response> reply);
    }

    public interface Browse {
        void open(String browseId, Consumer<Response> reply);

        void download(String downloadId, String path, Consumer<Response> reply);
    }

    interface Info {
        void read(Consumer<Response> reply);
    }

    interface IceBox {
        /** Any failure to decrypt or read the list is a GeneralSecurityException. */
        List<IceServer> open(String requestId, ByteString sealed) throws GeneralSecurityException;
    }

    private final MediaController media;
    private final Tunnels tunnels;
    private final Shell shell;
    private final Browse browse;
    private final Info info;
    private final IceBox iceBox;
    private final Consumer<Envelope.Builder> sender;

    RequestRouter(MediaController media, Tunnels tunnels, Shell shell, Browse browse, Info info, IceBox iceBox,
                  Consumer<Envelope.Builder> sender) {
        this.media = media;
        this.tunnels = tunnels;
        this.shell = shell;
        this.browse = browse;
        this.info = info;
        this.iceBox = iceBox;
        this.sender = sender;
    }

    void handle(Envelope envelope) {
        Request request = envelope.getRequest();
        String id = envelope.getRequestId();
        AppLog.i("router", id, "request " + request.getCmdCase());
        Reply reply = new Reply(id, envelope.getPeerId());
        try {
            switch (request.getCmdCase()) {
                case START_STREAM:
                    startStream(id, envelope.getPeerId(), request.getStartStream(), reply);
                    break;
                case STOP_STREAM:
                case UPDATE_STREAM:
                case START_RECORDING:
                case STOP_RECORDING:
                    media.handle(id, envelope.getPeerId(), request, reply::accept);
                    break;
                case START_TUNNEL:
                    tunnels.start(id, request.getStartTunnel().getTunnelId(), reply);
                    break;
                case STOP_TUNNEL:
                    tunnels.stop(id, request.getStopTunnel().getTunnelId(), reply);
                    break;
                case OPEN_SHELL:
                    shell.open(request.getOpenShell().getShellId(), reply);
                    break;
                case OPEN_BROWSE:
                    browse.open(request.getOpenBrowse().getBrowseId(), reply);
                    break;
                case OPEN_DOWNLOAD:
                    browse.download(request.getOpenDownload().getDownloadId(), request.getOpenDownload().getPath(), reply);
                    break;
                case GET_INFO:
                    info.read(reply);
                    break;
                default:
                    reply.accept(Protocol.error(ErrorCode.ERROR_CODE_UNSUPPORTED,
                            "This version of the phone app does not know that command."));
            }
        } catch (RuntimeException e) {
            AppLog.e("router", "request failed rid=" + id, e);
            if (!reply.sent) {
                reply.accept(Protocol.internalError());
            }
        }
    }

    private void startStream(String id, String peerId, StartStream command, Reply reply) {
        List<IceServer> iceServers;
        try {
            iceServers = iceBox.open(id, command.getSealedIce());
        } catch (GeneralSecurityException e) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_INTERNAL,
                    "The phone could not read the video servers. Try again."));
            return;
        }
        media.startStream(id, peerId, command.toBuilder().clearSealedIce().build(), iceServers, reply::accept);
    }

    private final class Reply implements Consumer<Response> {
        private final String requestId;
        private final String peerId;
        private boolean sent;

        Reply(String requestId, String peerId) {
            this.requestId = requestId;
            this.peerId = peerId;
        }

        @Override
        public void accept(Response response) {
            if (sent) {
                AppLog.w("router", requestId, "second answer dropped");
                return;
            }
            sent = true;
            if (response.hasError()) {
                AppLog.w("router", requestId, "answer " + response.getError().getCode() + ": "
                        + response.getError().getMessage());
            } else {
                AppLog.i("router", requestId, "answer " + response.getResultCase());
            }
            sender.accept(Envelope.newBuilder().setRequestId(requestId).setPeerId(peerId).setResponse(response));
        }
    }
}
