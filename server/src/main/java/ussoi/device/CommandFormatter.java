package ussoi.device;

import ussoi.v1.Request;
import ussoi.v1.StreamMode;
import ussoi.v1.TunnelTransport;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * What a command asked for, in a few words for the command log. {@link DeviceSession} uses it for every request it
 * logs.
 */
final class CommandFormatter {
    /**
     * Describes the settings of a request, for example "WebRTC, camera 0, 1280x720, 30 fps".
     *
     * @param turnName the chosen TURN servers of a start_stream, if they were chosen by name, otherwise empty
     * @return the parts joined with commas, or an empty string if the command has nothing to add to its name
     */
    static String describe(Request request, String turnName) {
        List<String> parts = new ArrayList<>();
        switch (request.getCommandCase()) {
            case START_STREAM -> {
                var start = request.getStartStream();
                parts.add(mode(start.getMode()));
                video(parts, start.getVideo());
                if (start.getAudio()) parts.add("with sound");
                if (start.getTakeOver()) parts.add("take over");
                if (start.getTurnSelection().equals(IceServerProvider.NONE)) parts.add("no TURN");
                else if (!turnName.isEmpty()) parts.add("TURN " + turnName);
            }
            case UPDATE_STREAM -> update(parts, request.getUpdateStream());
            case START_RECORDING -> {
                video(parts, request.getStartRecording().getVideo());
                if (request.getStartRecording().getAudio()) parts.add("with sound");
            }
            case START_TUNNEL -> {
                parts.add(request.getStartTunnel().getTunnelId());
                transport(parts, request.getStartTunnel().getTransport());
            }
            case STOP_TUNNEL -> parts.add(request.getStopTunnel().getTunnelId());
            case OPEN_DOWNLOAD -> parts.add(request.getOpenDownload().getPath());
            default -> { }
        }
        return String.join(", ", parts);
    }

    private static void transport(List<String> parts, TunnelTransport transport) {
        switch (transport) {
            case TUNNEL_TRANSPORT_AUTO -> parts.add("automatic path");
            case TUNNEL_TRANSPORT_WEBSOCKET -> parts.add("WebSocket");
            case TUNNEL_TRANSPORT_UDP -> parts.add("UDP");
            case TUNNEL_TRANSPORT_UDP_TURN -> parts.add("UDP through TURN");
            default -> { }
        }
    }

    private static String mode(StreamMode mode) {
        return mode == StreamMode.STREAM_MODE_WEBRTC ? "WebRTC" : mode == StreamMode.STREAM_MODE_H264_UDP ? "H.264" : "unknown mode";
    }

    /** Adds camera, size, frame rate and, unless it is automatic (0), the bitrate. */
    private static void video(List<String> parts, VideoConfig video) {
        parts.add("camera " + video.getCameraId());
        parts.add(video.getWidth() + "x" + video.getHeight());
        parts.add(video.getFps() + " fps");
        if (video.getBitrateBps() != 0) parts.add(kbps(video.getBitrateBps()));
    }

    /** Adds only the settings that the update changes. */
    private static void update(List<String> parts, UpdateStream update) {
        if (update.hasPaused()) parts.add(update.getPaused() ? "pause" : "resume");
        if (update.hasAudioMuted()) parts.add(update.getAudioMuted() ? "mute" : "unmute");
        if (update.hasRotationDegrees()) parts.add("rotate to " + update.getRotationDegrees());
        if (update.hasCameraId()) parts.add("camera " + update.getCameraId());
        if (update.hasBitrateBps()) parts.add(update.getBitrateBps() == 0 ? "automatic bitrate" : kbps(update.getBitrateBps()));
    }

    /** Reads the bitrate as unsigned, as it is in the message. */
    private static String kbps(int bps) {
        return Integer.toUnsignedLong(bps) / 1000 + " kbit/s";
    }

    private CommandFormatter() {}
}
