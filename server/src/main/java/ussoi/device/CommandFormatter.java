package ussoi.device;

import ussoi.v1.CameraView;
import ussoi.v1.Request;
import ussoi.v1.ShowVideo;
import ussoi.v1.StartRecording;
import ussoi.v1.StreamMode;
import ussoi.v1.TunnelTransport;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.ViewLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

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
                if (start.hasView()) view(parts, start.getView());
                else parts.add("camera " + start.getVideo().getCameraId());
                quality(parts, start.getVideo());
                if (start.getAudio()) parts.add("with sound");
                if (start.getTakeOver()) parts.add("take over");
                if (start.getTurnSelection().equals(IceServerProvider.NONE)) parts.add("no TURN");
                else if (!turnName.isEmpty()) parts.add("TURN " + turnName);
            }
            case UPDATE_STREAM -> update(parts, request.getUpdateStream());
            case START_RECORDING -> parts.add(recordings(request.getStartRecording()));
            case STOP_RECORDING -> {
                List<String> ids = request.getStopRecording().getCameraIdsList();
                if (!ids.isEmpty()) parts.add(cameras(ids));
            }
            case ADJUST_CAMERA -> {
                var adjust = request.getAdjustCamera();
                parts.add("camera " + adjust.getCameraId());
                if (adjust.hasLight()) parts.add(adjust.getLight() ? "light on" : "light off");
                if (adjust.hasZoom()) parts.add("zoom " + adjust.getZoom());
            }
            case SAVE_EVENT_RULE -> {
                var rule = request.getSaveEventRule().getRule();
                parts.add(rule.getTrigger().name().replace("EVENT_TRIGGER_", "").toLowerCase(Locale.ROOT).replace('_', ' '));
                parts.add(rule.getEnabled() ? "on" : "off");
                if (rule.getThreshold() > 0) parts.add("at " + rule.getThreshold());
                if (rule.hasArea()) {
                    var area = rule.getArea();
                    if (!area.getName().isEmpty()) parts.add(area.getName());
                    parts.add(String.format(Locale.ROOT, "%.5f %.5f within %d m", area.getLatitude(), area.getLongitude(), area.getRadiusM())
                            + (area.getCornersCount() > 0 ? ", fence with " + area.getCornersCount() + " corners" : ""));
                }
                if (rule.getAlertSound()) parts.add("alert with sound");
                if (rule.getAlarmSound()) parts.add("with SOS sound");
                if (rule.getAlarmLight()) parts.add("with SOS light");
            }
            case REMOVE_EVENT_RULE -> parts.add(request.getRemoveEventRule().getRuleId());
            case SET_ALARM -> {
                var alarm = request.getSetAlarm();
                if (alarm.getSound()) parts.add("sound");
                if (alarm.getLight()) parts.add("light");
                if (parts.isEmpty()) parts.add("off");
            }
            case START_TUNNEL -> {
                parts.add(request.getStartTunnel().getTunnelId());
                transport(parts, request.getStartTunnel().getTransport());
            }
            case STOP_TUNNEL -> parts.add(request.getStopTunnel().getTunnelId());
            case OPEN_DOWNLOAD -> parts.add(request.getOpenDownload().getPath());
            case OPEN_PICTURE -> parts.add(request.getOpenPicture().hasPath() ? request.getOpenPicture().getPath()
                    : "camera " + request.getOpenPicture().getCameraId());
            default -> { }
        }
        return String.join(", ", parts);
    }

    /** Describes what a page was asked to show. What was left to the page is left out. */
    static String describe(ShowVideo wish) {
        if (!wish.getOn()) return "stop";
        List<String> parts = new ArrayList<>();
        if (wish.getMode() != StreamMode.STREAM_MODE_UNSPECIFIED) parts.add(mode(wish.getMode()));
        if (wish.getHighFrameRate()) parts.add("high frame rate");
        if (wish.hasView()) view(parts, wish.getView());
        if (wish.getVideo().getWidth() > 0) parts.add(wish.getVideo().getWidth() + "x" + wish.getVideo().getHeight());
        if (wish.getVideo().getFps() > 0) parts.add(wish.getVideo().getFps() + " fps");
        if (wish.getAudio()) parts.add("with sound");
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

    /** Adds the cameras of a picture and, if there are several, how they are arranged. */
    private static void view(List<String> parts, CameraView view) {
        parts.add(cameras(view.getCameraIdsList()));
        if (view.getCameraIdsCount() > 1) parts.add(layout(view.getLayout()));
    }

    /** Keeps the order, because the first camera of a view has the largest place. */
    private static String cameras(List<String> ids) {
        if (ids.isEmpty()) return "no camera";
        return (ids.size() == 1 ? "camera " : "cameras ") + String.join(" + ", ids);
    }

    private static String layout(ViewLayout layout) {
        return switch (layout) {
            case VIEW_LAYOUT_UNSPECIFIED, VIEW_LAYOUT_EQUAL -> "equal";
            case VIEW_LAYOUT_ONE_LARGE -> "one large";
            case VIEW_LAYOUT_SIDE_BY_SIDE -> "side by side";
            case UNRECOGNIZED -> "unknown layout";
        };
    }

    /** Gives every camera with its own settings, with semicolons between the cameras. */
    private static String recordings(StartRecording start) {
        if (start.getCamerasCount() == 0) return recording(start.getVideo(), start.getAudio());
        return start.getCamerasList().stream().map(c -> recording(c.getVideo(), c.getAudio()))
                .collect(Collectors.joining("; "));
    }

    private static String recording(VideoConfig video, boolean audio) {
        List<String> parts = new ArrayList<>();
        parts.add("camera " + video.getCameraId());
        quality(parts, video);
        if (audio) parts.add("with sound");
        return String.join(", ", parts);
    }

    /** Adds size, frame rate and, unless it is automatic (0), the bitrate. */
    private static void quality(List<String> parts, VideoConfig video) {
        parts.add(video.getWidth() + "x" + video.getHeight());
        parts.add(video.getFps() + " fps");
        if (video.getBitrateBps() != 0) parts.add(kbps(video.getBitrateBps()));
    }

    /** Adds only the settings that the update changes. */
    private static void update(List<String> parts, UpdateStream update) {
        if (update.hasPaused()) parts.add(update.getPaused() ? "pause" : "resume");
        if (update.hasAudioMuted()) parts.add(update.getAudioMuted() ? "mute" : "unmute");
        if (update.hasRotationDegrees()) parts.add("rotate to " + update.getRotationDegrees());
        if (update.hasView()) view(parts, update.getView());  // the phone then ignores camera_id
        else if (update.hasCameraId()) parts.add("camera " + update.getCameraId());
        if (update.hasBitrateBps()) parts.add(update.getBitrateBps() == 0 ? "automatic bitrate" : kbps(update.getBitrateBps()));
    }

    /** Reads the bitrate as unsigned, as it is in the message. */
    private static String kbps(int bps) {
        return Integer.toUnsignedLong(bps) / 1000 + " kbit/s";
    }

    private CommandFormatter() {}
}
