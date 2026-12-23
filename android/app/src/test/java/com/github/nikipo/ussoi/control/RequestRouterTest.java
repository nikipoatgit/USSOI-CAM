package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.media.MediaController;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.Camera;
import ussoi.v1.Envelope;
import ussoi.v1.ErrorCode;
import ussoi.v1.GetInfo;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StartTunnel;
import ussoi.v1.StopStream;

public class RequestRouterTest {

    private final List<Envelope> sent = new ArrayList<>();
    private final List<MediaController.Reply> mediaReplies = new ArrayList<>();
    private boolean mediaThrows;
    private String startedTunnel;

    private final RequestRouter router = new RequestRouter(new FakeMedia(), new RequestRouter.Tunnels() {
        @Override
        public void start(String requestId, String tunnelId, Consumer<Response> reply) {
            startedTunnel = tunnelId;
            reply.accept(Protocol.ok());
        }

        @Override
        public void stop(String requestId, String tunnelId, Consumer<Response> reply) {
            reply.accept(Protocol.ok());
        }
    }, reply -> reply.accept(Protocol.ok()), envelope -> sent.add(envelope.build()));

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
    public void routesTunnelsAndInfo() {
        ask(Request.newBuilder().setStartTunnel(StartTunnel.newBuilder().setTunnelId("usb-0")));
        ask(Request.newBuilder().setGetInfo(GetInfo.getDefaultInstance()));
        assertEquals("usb-0", startedTunnel);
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

    private final class FakeMedia implements MediaController {
        @Override
        public List<Camera> cameras() {
            return Collections.emptyList();
        }

        @Override
        public void setIceServers(List<IceServer> servers) {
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
        public void onPeerGone(String peerId) {
        }

        @Override
        public void setVideoShare(int percent) {
        }

        @Override
        public void shutdown(Runnable done) {
        }
    }
}
