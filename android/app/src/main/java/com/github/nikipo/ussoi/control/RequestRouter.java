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
import ussoi.v1.OpenPicture;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.StartStream;
import ussoi.v1.TunnelTransport;

/**
 * Gives each request to the part that handles it and sends exactly one answer. Control thread only.
 * {@link Session} creates it. The parts may answer later, but must do so on the control thread.
 */
public final class RequestRouter {

    /** The serial tunnels, as far as requests need them. */
    public interface TunnelHandler {
        /**
         * Opens the tunnel. The reply comes when it is open or the first try has failed.
         *
         * @param transport how the bytes shall travel; unspecified for the last choice
         */
        void start(String requestId, String tunnelId, TunnelTransport transport, Consumer<Response> reply);

        /** Closes the tunnel and then replies. */
        void stop(String requestId, String tunnelId, Consumer<Response> reply);
    }

    /** The remote shell, as far as requests need it. */
    public interface ShellHandler {
        /**
         * Starts a shell and connects it to the server, then replies.
         *
         * @param shellId id from the server, for the shell's own socket
         */
        void open(String shellId, Consumer<Response> reply);
    }

    /** Files and other data of the phone for an admin, as far as requests need them. */
    public interface BrowseHandler {
        /**
         * Starts a session and connects it to the server, then replies.
         *
         * @param browseSessionId id from the server, for the session's own socket
         * @param sealedKey       its key, encrypted for this phone. Empty from a server that does not encrypt
         */
        void open(String browseSessionId, ByteString sealedKey, Consumer<Response> reply);

        /**
         * Starts to send a file or folder over a socket of its own, then replies.
         *
         * @param downloadId id from the server, for that socket
         * @param path       the path as the browser sent it, not checked yet
         */
        void download(String downloadId, String path, Consumer<Response> reply);

        /** Like {@link #download} for a picture file, as a JPEG with at most {@code longSide} pixels. */
        void sendPicture(String downloadId, String path, int longSide, Consumer<Response> reply);

        /** Like {@link #download} for a picture that was just taken. It needs no access to files. */
        void sendPhoto(String downloadId, byte[] jpeg, Consumer<Response> reply);
    }

    /** The rules for events and the alarm, as far as requests need them. */
    public interface EventHandler {
        /** Handles save_event_rule, remove_event_rule or set_alarm, then replies. */
        void handle(Request request, Consumer<Response> reply);
    }

    /** Reads the details of the phone for {@code get_device_info}. */
    interface DeviceInfoReader {
        void read(Consumer<Response> reply);
    }

    /** Opens the encrypted list of ICE servers that comes with each {@code start_stream}. */
    interface IceServerDecryptor {
        /** Any failure to decrypt or read the list is a GeneralSecurityException. */
        List<IceServer> open(String requestId, ByteString sealed) throws GeneralSecurityException;
    }

    private final MediaController media;
    private final TunnelHandler tunnels;
    private final ShellHandler shell;
    private final BrowseHandler browse;
    private final EventHandler events;
    private final DeviceInfoReader info;
    private final IceServerDecryptor iceServerDecryptor;
    /** Sends an answer to the server. */
    private final Consumer<Envelope.Builder> sender;

    RequestRouter(MediaController media, TunnelHandler tunnels, ShellHandler shell, BrowseHandler browse,
                  EventHandler events, DeviceInfoReader info, IceServerDecryptor iceServerDecryptor,
                  Consumer<Envelope.Builder> sender) {
        this.media = media;
        this.tunnels = tunnels;
        this.shell = shell;
        this.browse = browse;
        this.events = events;
        this.info = info;
        this.iceServerDecryptor = iceServerDecryptor;
        this.sender = sender;
    }

    /**
     * Handles one request. Also an unknown command and an unexpected exception get an answer.
     *
     * @param envelope a message whose body is a request
     */
    void handle(Envelope envelope) {
        Request request = envelope.getRequest();
        String id = envelope.getRequestId();
        AppLog.i("router", id, "request " + request.getCommandCase());
        Reply reply = new Reply(id, envelope.getPeerId());
        try {
            switch (request.getCommandCase()) {
                case START_STREAM:
                    startStream(id, envelope.getPeerId(), request.getStartStream(), reply);
                    break;
                case STOP_STREAM:
                case UPDATE_STREAM:
                case START_RECORDING:
                case STOP_RECORDING:
                case ADJUST_CAMERA:
                    media.handle(id, envelope.getPeerId(), request, reply::accept);
                    break;
                case START_TUNNEL:
                    tunnels.start(id, request.getStartTunnel().getTunnelId(),
                            request.getStartTunnel().getTransport(), reply);
                    break;
                case STOP_TUNNEL:
                    tunnels.stop(id, request.getStopTunnel().getTunnelId(), reply);
                    break;
                case OPEN_SHELL:
                    shell.open(request.getOpenShell().getShellId(), reply);
                    break;
                case OPEN_BROWSE_SESSION:
                    browse.open(request.getOpenBrowseSession().getBrowseSessionId(), request.getOpenBrowseSession().getSealedKey(), reply);
                    break;
                case OPEN_DOWNLOAD:
                    browse.download(request.getOpenDownload().getDownloadId(), request.getOpenDownload().getPath(), reply);
                    break;
                case OPEN_PICTURE:
                    picture(id, request.getOpenPicture(), reply);
                    break;
                case SAVE_EVENT_RULE:
                case REMOVE_EVENT_RULE:
                case SET_ALARM:
                    events.handle(request, reply);
                    break;
                case GET_DEVICE_INFO:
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

    private void picture(String id, OpenPicture wanted, Reply reply) {
        int longSide = Math.max(200, Math.min(wanted.getLongSide(), 4096));
        if (wanted.hasPath()) {
            browse.sendPicture(wanted.getDownloadId(), wanted.getPath(), longSide, reply);
            return;
        }
        media.takePicture(id, wanted.getCameraId(), longSide, (jpeg, error) -> {
            if (error != null) reply.accept(Protocol.error(error));
            else browse.sendPhoto(wanted.getDownloadId(), jpeg, reply);
        });
    }

    /** Opens the ICE servers first. If that fails, nothing starts. */
    private void startStream(String id, String peerId, StartStream command, Reply reply) {
        List<IceServer> iceServers;
        try {
            iceServers = iceServerDecryptor.open(id, command.getSealedIceServers());
        } catch (GeneralSecurityException e) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_INTERNAL,
                    "The phone could not read the video servers. Try again."));
            return;
        }
        media.startStream(id, peerId, command.toBuilder().clearSealedIceServers().build(), iceServers, reply::accept);
    }

    /** The answer to one request. Only the first one is sent, later ones are dropped and logged. */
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
