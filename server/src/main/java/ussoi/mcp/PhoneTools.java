package ussoi.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.device.DeviceRegistry;
import ussoi.device.DeviceSession;
import ussoi.device.DeviceSession.Snapshot;
import ussoi.http.ApiResponse;
import ussoi.v1.Camera;
import ussoi.v1.CameraRecording;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.EventRule;
import ussoi.v1.EventSupport;
import ussoi.v1.Location;
import ussoi.v1.RecordingState;
import ussoi.v1.Request;
import ussoi.v1.SaveEventRule;
import ussoi.v1.SetAlarm;
import ussoi.v1.StartRecording;
import ussoi.v1.StopRecording;
import ussoi.v1.StreamMode;
import ussoi.v1.Telemetry;
import ussoi.v1.VideoConfig;
import ussoi.v1.VideoSize;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * What an AI agent can do with a phone. Each tool answers with text, mostly JSON. Names of fields say their unit, because
 * the agent has nothing else to go by. What a tool does to the phone is logged like the command of a user.
 */
public final class PhoneTools {
    private static final int MAX_ALERTS = 100;
    private static final int USUAL_ALERTS = 20;
    /** The best size for a recording, as in the web UI. */
    private static final int LONG_SIDE = 1920;
    private static final int SHORT_SIDE = 1080;
    private static final int FPS = 30;

    /** A tool that could not do its work. The agent gets the message. It carries no stack trace. */
    static final class Failure extends RuntimeException {
        Failure(String message) {
            super(message, null, false, false);
        }
    }

    /** Does the work of a tool. It may throw a {@link Failure}. */
    private interface Work {
        CompletableFuture<String> run(Call call);
    }

    /** One use of a tool. */
    private record Call(McpStore.Link link, DeviceSession session, Snapshot phone, JsonNode arguments) {}

    /** @param controls whether the link must allow control */
    private record Tool(String name, String title, String description, ObjectNode properties, List<String> required,
                        boolean controls, Work work) {}

    private final DeviceStore store;
    private final DeviceRegistry devices;
    private final EventLog events;
    private final List<Tool> tools;

    public PhoneTools(DeviceStore store, DeviceRegistry devices, EventLog events) {
        this.store = store;
        this.devices = devices;
        this.events = events;
        ObjectNode none = ApiResponse.object();
        ObjectNode limit = ApiResponse.object();
        limit.putObject("limit").put("type", "integer").put("minimum", 1).put("maximum", MAX_ALERTS)
                .put("description", "How many, " + USUAL_ALERTS + " if left out.");
        ObjectNode camera = ApiResponse.object();
        camera.putObject("camera_id").put("type", "string")
                .put("description", "From get_status. If left out, the first camera that is connected.");
        ObjectNode sos = ApiResponse.object();
        sos.putObject("sound").put("type", "boolean").put("description", "Sound SOS as loud as the phone can.");
        sos.putObject("light").put("type", "boolean").put("description", "Blink SOS with the light of the phone.");
        ObjectNode event = ApiResponse.object();
        event.putObject("event_id").put("type", "string").put("description", "From get_status.");
        event.putObject("on").put("type", "boolean");
        tools = List.of(
                new Tool("get_status", "Get status", "Whether the phone is online, its battery, network, location,"
                        + " cameras, video, recording, SOS, and the events it watches for. Times are UTC.",
                        none, List.of(), false, call -> done(status(call.phone).toString())),
                new Tool("get_alerts", "Get alerts", "What the events of the phone noticed, newest first, such as a low"
                        + " battery, movement, or leaving an area. Times are UTC.", limit, List.of(), false, this::alerts),
                new Tool("start_recording", "Start recording", "Records video with sound into a file on the phone. It goes"
                        + " on until stop_recording.", camera, List.of(), true, this::startRecording),
                new Tool("stop_recording", "Stop recording", "Stops all recordings and saves their files on the phone.",
                        none, List.of(), true, call -> send(call, Request.newBuilder()
                        .setStopRecording(StopRecording.getDefaultInstance()), "The recording stops.")),
                new Tool("start_sos", "Start SOS", "Makes the phone sound or blink SOS for up to 10 minutes, to find it or to"
                        + " call attention. It is very loud: use it only when the user asks for it.",
                        sos, List.of(), true, this::startSos),
                new Tool("stop_sos", "Stop SOS", "Stops the SOS sound and light.", none, List.of(), true,
                        call -> send(call, Request.newBuilder().setSetAlarm(SetAlarm.getDefaultInstance()), "SOS is off.")),
                new Tool("set_event", "Switch an event on or off", "Switches one of the events that the phone watches for on"
                        + " or off. People get an alert when an event that is on happens.",
                        event, List.of("event_id", "on"), true, this::setEvent));
    }

    /** How the log names an agent: with the admin who made its link. */
    static String actor(McpStore.Link link) {
        return "AI agent of " + link.userId();
    }

    /** Whether there is such a tool for a link with this access. */
    boolean has(String name, boolean canControl) {
        return find(name, canControl).isPresent();
    }

    private Optional<Tool> find(String name, boolean canControl) {
        return tools.stream().filter(tool -> tool.name.equals(name) && (canControl || !tool.controls)).findFirst();
    }

    /** The tools in the form of {@code tools/list}, always in the same order. */
    ArrayNode list(boolean canControl) {
        ArrayNode result = ApiResponse.array();
        for (Tool tool : tools) {
            if (tool.controls && !canControl) continue;
            ObjectNode one = result.addObject().put("name", tool.name).put("title", tool.title).put("description", tool.description);
            ObjectNode schema = one.putObject("inputSchema").put("type", "object").put("additionalProperties", false);
            schema.set("properties", tool.properties.deepCopy());
            if (!tool.required.isEmpty()) tool.required.forEach(schema.putArray("required")::add);
            one.putObject("annotations").put("readOnlyHint", !tool.controls).put("destructiveHint", false)
                    .put("openWorldHint", false);
        }
        return result;
    }

    /**
     * Runs a tool.
     *
     * @param name one that {@link #has} accepted
     * @param arguments missing or an object
     * @return the text for the agent. It fails with a {@link Failure} if the tool could not do its work
     */
    CompletableFuture<String> call(McpStore.Link link, String name, JsonNode arguments) {
        Tool tool = find(name, link.canControl()).orElseThrow();
        // Asked again each time: what the admin who made the link may not see, the agent may not see either.
        return store.deviceOf(link.userId(), link.deviceId()).thenCompose(device -> {
            if (device.isEmpty()) throw new Failure("This phone was removed from the server.");
            DeviceSession session = devices.session(device.get());
            return session.snapshot().thenCompose(phone -> tool.work.run(new Call(link, session, phone, arguments)));
        });
    }

    private static CompletableFuture<String> done(String text) {
        return CompletableFuture.completedFuture(text);
    }

    /** Sends a command to the phone and waits until it is done. */
    private CompletableFuture<String> send(Call call, Request.Builder request, String success) {
        return call.session.sendRequest(request.build(), actor(call.link), () -> {}).thenApply(problem -> {
            if (problem.isPresent()) throw new Failure(problem.get());
            return success;
        });
    }

    // ---- Look ----

    private static ObjectNode status(Snapshot phone) {
        ObjectNode out = ApiResponse.object().put("online", phone.online());
        if (!phone.online()) out.put("note", "The phone is offline. Everything below is what was known last.");
        if (phone.telemetry() != null) telemetry(phone, out.putObject("reading"));
        out.put("video_is_watched", switch (phone.state().getStream().getPhase()) {
            case PHASE_STARTING, PHASE_WAITING_FOR_PEER, PHASE_LIVE -> phone.online();
            default -> false;
        });
        RecordingState recording = phone.state().getRecording();
        out.put("recording", word(recording.getPhase().name()));
        if (recording.hasError()) out.put("recording_error", recording.getError().getMessage());
        out.put("sos_sound", phone.online() && phone.state().getAlarm().getSound());
        out.put("sos_light", phone.online() && phone.state().getAlarm().getLight());
        ArrayNode cameras = out.putArray("cameras");
        for (Camera camera : cameras(phone)) {
            cameras.addObject().put("camera_id", camera.getCameraId()).put("name", camera.getLabel())
                    .put("connected", !camera.getDisconnected())
                    .put("recording", phone.state().getCameraRecordingsList().stream()
                            .filter(r -> r.getCameraId().equals(camera.getCameraId())).findFirst()
                            .map(CameraRecordingState::getState).map(s -> word(s.getPhase().name())).orElse("off"));
        }
        ArrayNode rules = out.putArray("events");
        for (EventRule rule : phone.state().getEventRules().getRulesList()) {
            ObjectNode one = rules.addObject().put("event_id", rule.getRuleId())
                    .put("happens_when", rule.getTrigger().name().replace("EVENT_TRIGGER_", "").toLowerCase(Locale.ROOT))
                    .put("on", rule.getEnabled());
            if (rule.getThreshold() > 0) one.put("limit" + unit(rule), rule.getThreshold());
            if (rule.hasArea()) {
                one.put("area_name", rule.getArea().getName()).put("latitude", rule.getArea().getLatitude())
                        .put("longitude", rule.getArea().getLongitude()).put("radius_m", rule.getArea().getRadiusM());
            }
        }
        return out;
    }

    private static void telemetry(Snapshot phone, ObjectNode out) {
        Telemetry t = phone.telemetry();
        out.put("received_at", time(phone.telemetryAt()));
        if (t.hasBatteryPercent()) out.put("battery_percent", t.getBatteryPercent());
        if (t.hasBatteryCurrentMa()) out.put("battery_current_ma", t.getBatteryCurrentMa());
        if (t.hasBatteryTemperatureC()) out.put("battery_temperature_c", rounded(t.getBatteryTemperatureC()));
        if (!t.getNetworkType().isEmpty()) out.put("network", t.getNetworkType());
        if (t.hasWifiSignalDbm()) out.put("wifi_signal_dbm", t.getWifiSignalDbm());
        if (t.hasCellularSignalDbm()) out.put("cellular_signal_dbm", t.getCellularSignalDbm());
        if (!t.hasLocation()) return;
        Location l = t.getLocation();
        ObjectNode where = out.putObject("location").put("latitude", l.getLatitude()).put("longitude", l.getLongitude());
        if (l.getFixAtMs() > 0) where.put("measured_at", time(l.getFixAtMs()));
        if (l.hasAccuracyM()) where.put("accuracy_m", rounded(l.getAccuracyM()));
        if (l.hasSpeedMps()) where.put("speed_m_per_s", rounded(l.getSpeedMps()));
        if (l.hasAltitudeM()) where.put("altitude_m", rounded(l.getAltitudeM()));
    }

    private CompletableFuture<String> alerts(Call call) {
        JsonNode limit = call.arguments.path("limit");
        if (!limit.isMissingNode() && (!limit.isIntegralNumber() || limit.asInt() < 1 || limit.asInt() > MAX_ALERTS)) {
            throw new Failure("limit must be from 1 to " + MAX_ALERTS + ".");
        }
        return events.alerts(call.link.deviceId(), Long.MAX_VALUE, limit.asInt(USUAL_ALERTS)).thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            for (EventLog.Alert alert : all) result.addObject().put("at", time(alert.timestamp())).put("message", alert.message());
            return result.toString();
        });
    }

    // ---- Control ----

    private CompletableFuture<String> startRecording(Call call) {
        String wanted = call.arguments.path("camera_id").asText("");
        Camera camera = cameras(call.phone).stream()
                .filter(c -> wanted.isEmpty() ? !c.getDisconnected() : c.getCameraId().equals(wanted)).findFirst()
                .orElseThrow(() -> new Failure(wanted.isEmpty() ? "The phone has no camera." : "There is no such camera."));
        VideoConfig video = recordingVideo(camera);
        StartRecording.Builder start = StartRecording.newBuilder().setMode(StreamMode.STREAM_MODE_WEBRTC);
        if (call.phone.hello().hasMultiCamera()) {
            // Only one recording at a time can have the sound of the microphone.
            boolean silent = call.phone.state().getCameraRecordingsList().stream().anyMatch(r -> r.getWaitingForCamera()
                    || r.getState().getPhase() == RecordingState.Phase.PHASE_ON);
            start.addCameras(CameraRecording.newBuilder().setVideo(video).setAudio(!silent));
        } else {
            start.setVideo(video).setAudio(true);
        }
        return send(call, Request.newBuilder().setStartRecording(start), "Recording with the camera \"" + camera.getLabel()
                + "\" in " + video.getWidth() + "x" + video.getHeight() + ". Check get_status to see that it runs.");
    }

    /** The largest size up to 1920x1080, at 30 pictures a second or the nearest rate below. The phone picks the bitrate. */
    static VideoConfig recordingVideo(Camera camera) {
        VideoSize size = camera.getSizesList().stream().filter(s -> Math.max(s.getWidth(), s.getHeight()) <= LONG_SIDE
                        && Math.min(s.getWidth(), s.getHeight()) <= SHORT_SIDE)
                .max(Comparator.<VideoSize>comparingInt(PhoneTools::rate).thenComparingInt(s -> s.getWidth() * s.getHeight()))
                .or(() -> camera.getSizesList().stream().min(Comparator.comparingInt(s -> s.getWidth() * s.getHeight())))
                .orElseThrow(() -> new Failure("This camera cannot record."));
        return VideoConfig.newBuilder().setCameraId(camera.getCameraId()).setWidth(size.getWidth())
                .setHeight(size.getHeight()).setFps(rate(size)).build();
    }

    private static int rate(VideoSize size) {
        return size.getFpsList().stream().filter(fps -> fps <= FPS).max(Comparator.naturalOrder())
                .orElse(size.getFpsCount() > 0 ? size.getFps(0) : FPS);
    }

    private CompletableFuture<String> startSos(Call call) {
        boolean sound = call.arguments.path("sound").asBoolean();
        boolean light = call.arguments.path("light").asBoolean();
        EventSupport can = call.phone.hello().getEventSupport();
        if (!sound && !light) throw new Failure("Set sound or light to true.");
        if ((sound && !can.getAlarmSound()) || (light && !can.getAlarmLight())) {
            throw new Failure("This phone cannot do that. Its app may be too old, or it has no light.");
        }
        return send(call, Request.newBuilder().setSetAlarm(SetAlarm.newBuilder().setSound(sound).setLight(light)), "SOS is on.");
    }

    private CompletableFuture<String> setEvent(Call call) {
        String id = call.arguments.path("event_id").asText("");
        JsonNode on = call.arguments.path("on");
        if (!on.isBoolean()) throw new Failure("on must be true or false.");
        EventRule rule = call.phone.state().getEventRules().getRulesList().stream().filter(r -> r.getRuleId().equals(id))
                .findFirst().orElseThrow(() -> new Failure("There is no such event. See get_status."));
        return send(call, Request.newBuilder().setSaveEventRule(SaveEventRule.newBuilder()
                .setRule(rule.toBuilder().setEnabled(on.asBoolean()))), "The event is " + (on.asBoolean() ? "on." : "off."));
    }

    // ---- Words ----

    /** The cameras now: the list in the state goes before that of the hello, because cameras come and go. */
    private static List<Camera> cameras(Snapshot phone) {
        return phone.state().hasCameraList() ? phone.state().getCameraList().getCamerasList() : phone.hello().getCamerasList();
    }

    private static String word(String phase) {
        return phase.equals("PHASE_UNSPECIFIED") ? "off" : phase.replace("PHASE_", "").toLowerCase(Locale.ROOT);
    }

    private static String unit(EventRule rule) {
        return switch (rule.getTrigger()) {
            case EVENT_TRIGGER_BATTERY_LOW, EVENT_TRIGGER_BATTERY_CHARGED -> "_percent";
            case EVENT_TRIGGER_BATTERY_HOT -> "_c";
            case EVENT_TRIGGER_SPEED_HIGH -> "_km_per_h";
            case EVENT_TRIGGER_STORAGE_LOW -> "_free_gb";
            default -> "";
        };
    }

    private static String time(long ms) {
        return Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static double rounded(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
