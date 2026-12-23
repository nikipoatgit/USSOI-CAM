package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.media.MediaController;

import java.util.function.Consumer;

import ussoi.v1.Envelope;
import ussoi.v1.ErrorCode;
import ussoi.v1.Request;
import ussoi.v1.Response;

/** Gives each request to the part that handles it and sends exactly one answer. Control thread only. */
public final class RequestRouter {

    public interface Tunnels {
        void start(String requestId, String tunnelId, Consumer<Response> reply);

        void stop(String requestId, String tunnelId, Consumer<Response> reply);
    }

    interface Info {
        void read(Consumer<Response> reply);
    }

    private final MediaController media;
    private final Tunnels tunnels;
    private final Info info;
    private final Consumer<Envelope.Builder> sender;

    RequestRouter(MediaController media, Tunnels tunnels, Info info, Consumer<Envelope.Builder> sender) {
        this.media = media;
        this.tunnels = tunnels;
        this.info = info;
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
                reply.accept(Protocol.error(ErrorCode.ERROR_CODE_INTERNAL,
                        "The phone app had an internal error. Its log has the details."));
            }
        }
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
