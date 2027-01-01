package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.media.MediaController;

import com.google.protobuf.ByteString;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.Camera;
import ussoi.v1.Envelope;
import ussoi.v1.ErrorCode;
import ussoi.v1.GetDeviceInfo;
import ussoi.v1.IceServer;
import ussoi.v1.MultiCamera;
import ussoi.v1.OpenBrowseSession;
import ussoi.v1.OpenDownload;
import ussoi.v1.OpenShell;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StartTunnel;
import ussoi.v1.StopStream;
import ussoi.v1.TunnelTransport;

public class RequestRouterTest {

    private final List<Envelope> sent = new ArrayList<>();
    private final List<MediaController.Reply> mediaReplies = new ArrayList<>();
    private boolean mediaThrows;
    private String startedTunnel;
    private String openedShell;
    private String opened = "";
    private StartStream startedStream;
    private List<IceServer> startedIce;

    private final RequestRouter router = new RequestRouter(new FakeMedia(), new RequestRouter.TunnelHandler() {
        @Override
        public void start(String requestId, String tunnelId, TunnelTransport transport, Consumer<Response> reply) {
            startedTunnel = tunnelId + " " + transport.getNumber();
            reply.accept(Protocol.ok());
        }

        @Override
        public void stop(String requestId, String tunnelId, Consumer<Response> reply) {
            reply.accept(Protocol.ok());
        }
    }, (shellId, reply) -> {
        openedShell = shellId;
        reply.accept(Protocol.ok());
    }, new FakeBrowse(), (request, reply) -> reply.accept(Protocol.ok()), reply -> reply.accept(Protocol.ok()), this::openIce, envelope -> sent.add(envelope.build()));

    private List<IceServer> openIce(String requestId, ByteString sealed) throws GeneralSecurityException {
        if (!sealed.toStringUtf8().equals("box for " + requestId)) throw new GeneralSecurityException("secret detail");
        return Collections.singletonList(IceServer.newBuilder().addUrls("stun:test.invalid").build());
    }

    private void ask(Request.Builder request) {
        router.handle(Envelope.newBuilder().setRequestId("r1").setPeerId("p1").setRequest(request).build());
    }

    @Test
    public void answersOnceToTheAskingPeer() {
        ask(Request.newBuilder().setStopStream(StopStream.getDefaultInstance()));
        assertTrue(sent.isEmpty());
        mediaReplies.get(0).send(Protocol.ok());
        mediaReplies.get(0).send(Protocol.ok());
        assertEquals(1, sent.size());
        assertEquals("r1", sent.get(0).getRequestId());
        assertEquals("p1", sent.get(0).getPeerId());
        assertTrue(sent.get(0).getResponse().hasOk());
    }

    @Test
    public void startGetsItsIceServersWithoutTheBox() {
        ask(Request.newBuilder().setStartStream(StartStream.newBuilder().setAudio(true)
                .setSealedIceServers(ByteString.copyFromUtf8("box for r1"))));
        assertEquals(StartStream.newBuilder().setAudio(true).build(), startedStream);
        assertEquals("stun:test.invalid", startedIce.get(0).getUrls(0));
        assertTrue(sent.isEmpty());
        mediaReplies.get(0).send(Protocol.ok());
        assertEquals(1, sent.size());
    }

    @Test
    public void anUnreadableBoxIsAnsweredOnceAndStartsNothing() {
        ask(Request.newBuilder().setStartStream(StartStream.newBuilder()
                .setSealedIceServers(ByteString.copyFromUtf8("box for r2"))));
        assertEquals(1, sent.size());
        assertEquals(ErrorCode.ERROR_CODE_INTERNAL, sent.get(0).getResponse().getError().getCode());
        assertEquals("The phone could not read the video servers. Try again.",
                sent.get(0).getResponse().getError().getMessage());
        assertTrue(mediaReplies.isEmpty());
        assertNull(startedStream);
    }

    @Test
    public void routesTunnelsShellAndInfo() {
        ask(Request.newBuilder().setStartTunnel(StartTunnel.newBuilder().setTunnelId("usb-0")
                .setTransport(TunnelTransport.TUNNEL_TRANSPORT_UDP)));
        ask(Request.newBuilder().setGetDeviceInfo(GetDeviceInfo.getDefaultInstance()));
        ask(Request.newBuilder().setOpenShell(OpenShell.newBuilder().setShellId("s1")));
        assertEquals("usb-0 3", startedTunnel);
        assertEquals("s1", openedShell);
        assertEquals(3, sent.size());
    }

    @Test
    public void routesBrowsingAndDownloads() {
        ask(Request.newBuilder().setOpenBrowseSession(OpenBrowseSession.newBuilder().setBrowseSessionId("b1")
                .setSealedKey(ByteString.copyFromUtf8("key"))));
        ask(Request.newBuilder().setOpenDownload(OpenDownload.newBuilder().setDownloadId("d1").setPath("/x")));
        assertEquals("b1key d1/x", opened);
        assertEquals(2, sent.size());
    }

    @Test
    public void unknownCommandIsAnswered() {
        ask(Request.newBuilder());
        assertEquals(ErrorCode.ERROR_CODE_UNSUPPORTED, sent.get(0).getResponse().getError().getCode());
    }

    @Test
    public void crashInAHandlerIsAnswered() {
        mediaThrows = true;
        ask(Request.newBuilder().setStopStream(StopStream.getDefaultInstance()));
        assertEquals(1, sent.size());
        assertEquals(ErrorCode.ERROR_CODE_INTERNAL, sent.get(0).getResponse().getError().getCode());
    }

    private final class FakeBrowse implements RequestRouter.BrowseHandler {
        @Override
        public void sendPicture(String downloadId, String path, int longSide, Consumer<Response> reply) {
            reply.accept(Protocol.ok());
        }

        @Override
        public void sendPhoto(String downloadId, byte[] jpeg, Consumer<Response> reply) {
            reply.accept(Protocol.ok());
        }

        @Override
        public void open(String browseSessionId, ByteString sealedKey, Consumer<Response> reply) {
            opened += browseSessionId + sealedKey.toStringUtf8();
            reply.accept(Protocol.ok());
        }

        @Override
        public void download(String downloadId, String path, Consumer<Response> reply) {
            opened += " " + downloadId + path;
            reply.accept(Protocol.ok());
        }
    }

    private final class FakeMedia implements MediaController {
        @Override
        public void takePicture(String requestId, String cameraId, int longSide, PictureReply reply) {
            reply.send(new byte[1], null);
        }

        @Override
        public List<Camera> cameras() {
            return Collections.emptyList();
        }

        @Override
        public MultiCamera multiCamera() {
            return null;
        }

        @Override
        public void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers,
                                Reply reply) {
            startedStream = command;
            startedIce = iceServers;
            mediaReplies.add(reply);
        }

        @Override
        public void handle(String requestId, String peerId, Request request, Reply reply) {
            if (mediaThrows) throw new IllegalStateException("test");
            mediaReplies.add(reply);
        }

        @Override
        public void onSignal(String peerId, Signal signal) {
        }

        @Override
        public void onPeerDisconnected(String peerId) {
        }

        @Override
        public void setVideoShare(int percent) {
        }

        @Override
        public void shutdown(Runnable done) {
        }
    }
}
