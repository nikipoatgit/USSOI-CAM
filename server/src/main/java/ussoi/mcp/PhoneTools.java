package ussoi.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.TextUtils;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.db.McpStore.Rights;
import ussoi.db.TelemetryLog;
import ussoi.db.TelemetryLog.LocationPoint;
import ussoi.device.DeviceRegistry;
import ussoi.device.DeviceSession;
import ussoi.device.DeviceSession.Snapshot;
import ussoi.http.ApiResponse;
import ussoi.v1.AdjustCamera;
import ussoi.v1.Camera;
import ussoi.v1.CameraRecording;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.DeviceIdentity;
import ussoi.v1.DeviceInfo;
import ussoi.v1.CameraView;
import ussoi.v1.EventArea;
import ussoi.v1.EventPoint;
import ussoi.v1.EventRule;
import ussoi.v1.EventSupport;
import ussoi.v1.EventTrigger;
import ussoi.v1.FolderEntry;
import ussoi.v1.Location;
import ussoi.v1.RecordingState;
import ussoi.v1.RemoveEventRule;
import ussoi.v1.Request;
import ussoi.v1.SaveEventRule;
import ussoi.v1.SetAlarm;
import ussoi.v1.ShowVideo;
import ussoi.v1.StartRecording;
import ussoi.v1.StartTunnel;
import ussoi.v1.StopRecording;
import ussoi.v1.StopTunnel;
import ussoi.v1.StreamMode;
import ussoi.v1.StreamState;
import ussoi.v1.Telemetry;
import ussoi.v1.TunnelState;
import ussoi.v1.TunnelTransport;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.VideoSize;
import ussoi.v1.ViewLayout;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * What an AI agent can do with a phone. Each tool answers with text, mostly JSON. Names of fields say their unit, because
 * the agent has nothing else to go by. What a tool does to the phone is logged like the command of a user.
 */
public final class PhoneTools {
    private static final String AGENT = "AI agent of ";
    /** Only for a shared link. */
    private static final String LIST_PHONES = "list_phones";
    private static final String GET_GUIDE = "get_guide";
    private static final int MAX_ALERTS = 100;
    private static final int MAX_POINTS = 100;
    private static final int USUAL_POINTS = 24;
    private static final long DAY_MS = 86_400_000;
    /** Readings of a route that are read at once, and how often. Together more than a phone sends in a day. */
    private static final int ROUTE_READINGS = 20_000;
    private static final int ROUTE_PARTS = 5;
    /** Less than the 60 s after which a silent connection is closed. */
    private static final int MAX_WAIT_S = 45;
    private static final int LOOK_EVERY_S = 2;
    /** What get_commands may show. Never what was typed in a shell or which files were opened. */
    private static final Set<String> SHOWN_COMMANDS = Set.of("start_stream", "stop_stream", "update_stream", "start_recording", "stop_recording",
            "adjust_camera", "save_event_rule", "remove_event_rule", "set_alarm", "start_tunnel", "stop_tunnel", "open_picture");
    /** Agents may ask people before they use these. */
    private static final Set<String> DESTRUCTIVE = Set.of("remove_event", "run_command");
    /** The long side of a picture, in pixels. Agents see no more detail in larger ones. */
    private static final int USUAL_PICTURE = 1280;
    private static final int MAX_PICTURE = 2048;
    /** Part of a file that is read at once, and how far into it an agent may go, in bytes. */
    private static final int MAX_TEXT = 40_000;
    private static final int MAX_OFFSET = 5_000_000;
    /** A line of a terminal cannot be longer. */
    private static final int MAX_COMMAND = 4000;
    private static final int USUAL_COMMAND_S = 15;
    private static final int MAX_COMMAND_S = 40;
    private static final int USUAL_ALERTS = 20;
    /** The best size for a recording, as in the web UI. */
    private static final int LONG_SIDE = 1920;
    private static final int SHORT_SIDE = 1080;
    private static final int FPS = 30;

    /** The modes of the live video, by the names that agents use. */
    private static final String WEBRTC = "webrtc";
    private static final String H264 = "h264";
    private static final String H264_HIGH = "h264_high_frame_rate";
    /** How long a page may take to start the video. The phone itself gives up after 15 s without a path. */
    private static final int VIDEO_START_S = 25;
    private static final int VIDEO_STOP_S = 10;
    private static final int VIDEO_LOOK_MS = 500;
    private static final int MIN_CORNERS = 3;
    private static final int MAX_CORNERS = 20;
    private static final double METERS_PER_DEGREE = Math.toRadians(6_371_000);

    /** A tool that could not do its work. The agent gets the message. It carries no stack trace. */
    static final class Failure extends RuntimeException {
        Failure(String message) {
            super(message, null, false, false);
        }
    }

    /** Does the work of a tool. It may throw a {@link Failure}. */
    private interface Work {
        /** @return the text, or an {@link Answer} with a picture */
        CompletableFuture<?> run(Call call);
    }

    /** What the agent gets. @param jpeg a picture, or null */
    record Answer(String text, byte[] jpeg) {}

    /** What a link must allow for a tool. */
    private enum Needs {
        NOTHING(rights -> true), CONTROL(Rights::control), PICTURES(Rights::pictures), FILES(Rights::files), SHELL(Rights::shell);

        private final Predicate<Rights> test;

        Needs(Predicate<Rights> test) {
            this.test = test;
        }
    }

    /** One use of a tool. */
    private record Call(McpStore.Link link, String deviceId, DeviceSession session, Snapshot phone, JsonNode arguments) {}

    /** @param changes whether it does something to the phone */
    private record Tool(String name, String title, String description, ObjectNode properties, List<String> required,
                        Needs needs, boolean changes, Work work) {
        Tool(String name, String title, String description, ObjectNode properties, List<String> required, boolean controls, Work work) {
            this(name, title, description, properties, required, controls ? Needs.CONTROL : Needs.NOTHING, controls, work);
        }
    }

    private final DeviceStore store;
    private final DeviceRegistry devices;
    private final EventLog events;
    private final TelemetryLog telemetry;
    private final PhoneAccess access;
    private final Skills skills;
    private final List<Tool> tools;

    public PhoneTools(DeviceStore store, DeviceRegistry devices, EventLog events, TelemetryLog telemetry, PhoneAccess access,
                      Skills skills) {
        this.store = store;
        this.devices = devices;
        this.events = events;
        this.telemetry = telemetry;
        this.access = access;
        this.skills = skills;
        ObjectNode none = ApiResponse.object();
        ObjectNode limit = ApiResponse.object();
        limit.putObject("limit").put("type", "integer").put("minimum", 1).put("maximum", MAX_ALERTS)
                .put("description", "How many, " + USUAL_ALERTS + " if left out.");
        ObjectNode camera = ApiResponse.object();
        camera.putObject("camera_ids").put("type", "array").put("description", "From get_status. If left out, the first camera"
                + " that is connected. Several record at once, each into its own file, if the phone can.").putObject("items").put("type", "string");
        camera.putObject("width").put("type", "integer").put("description", "A size from get_cameras. If left out, up to 1920x1080.");
        camera.putObject("height").put("type", "integer");
        camera.putObject("fps").put("type", "integer").put("description", "From get_cameras. If left out, about 30.");
        camera.putObject("bitrate_kbps").put("type", "integer").put("minimum", 1).put("maximum", 100_000)
                .put("description", "If left out, the phone chooses.");
        camera.putObject("sound").put("type", "boolean").put("description", "True if left out. Only one recording at a time has sound.");
        ObjectNode view = ApiResponse.object();
        view.putObject("camera_ids").put("type", "array").put("description", "From get_status. Several are joined in one"
                + " picture if the phone can, and the first gets the largest place.").putObject("items").put("type", "string");
        words(view.putObject("layout").put("description", "For several cameras."), "equal", "one_large", "side_by_side");
        view.putObject("bitrate_kbps").put("type", "integer").put("minimum", 1).put("maximum", 100_000);
        ObjectNode show = view.deepCopy();
        words(show.putObject("mode").put("description", "webrtc adapts to the connection and can have sound. h264 has no sound."
                + " h264_high_frame_rate needs a high speed camera, and the phone cannot record meanwhile."), WEBRTC, H264, H264_HIGH);
        show.putObject("width").put("type", "integer").put("description", "A size from get_cameras.");
        show.putObject("height").put("type", "integer");
        show.putObject("fps").put("type", "integer").put("description", "From get_cameras.");
        show.putObject("sound").put("type", "boolean").put("description", "Sound of the phone, only with webrtc. The user still has to press Listen.");
        ObjectNode change = view.deepCopy();
        change.putObject("paused").put("type", "boolean");
        change.putObject("rotation").put("type", "integer").put("description", "Turns the picture, only with webrtc.").putArray("enum").add(0).add(90).add(180).add(270);
        change.putObject("microphone").put("type", "boolean").put("description", "False mutes the phone in a video with sound.");
        ObjectNode serial = ApiResponse.object();
        serial.putObject("serial_id").put("type", "string").put("description", "From serial_devices in get_status.");
        ObjectNode openSerial = serial.deepCopy();
        words(openSerial.putObject("path").put("description", "How the bytes travel between phone and server. If left out, as last time."),
                "auto", "websocket", "udp", "udp_turn");
        ObjectNode sos = ApiResponse.object();
        sos.putObject("sound").put("type", "boolean").put("description", "Sound SOS as loud as the phone can.");
        sos.putObject("light").put("type", "boolean").put("description", "Blink SOS with the light of the phone.");
        ObjectNode event = ApiResponse.object();
        event.putObject("event_id").put("type", "string").put("description", "From get_status.");
        event.putObject("on").put("type", "boolean");
        ObjectNode range = ApiResponse.object();
        range.putObject("from").put("type", "string").put("description", "Time in UTC, such as 2027-01-31T08:00:00Z. If left out, a day before \"to\".");
        range.putObject("to").put("type", "string").put("description", "Time in UTC. If left out, now.");
        ObjectNode history = range.deepCopy();
        history.putObject("points").put("type", "integer").put("minimum", 1).put("maximum", MAX_POINTS)
                .put("description", "How many readings, spread over the time. " + USUAL_POINTS + " if left out.");
        ObjectNode wait = ApiResponse.object();
        wait.putObject("seconds").put("type", "integer").put("minimum", 1).put("maximum", MAX_WAIT_S)
                .put("description", "How long to wait, " + MAX_WAIT_S + " if left out.");
        ObjectNode stop = ApiResponse.object();
        stop.putObject("camera_id").put("type", "string").put("description", "Stop only this camera. If left out, all.");
        ObjectNode adjust = ApiResponse.object();
        adjust.putObject("camera_id").put("type", "string").put("description", "From get_status.");
        adjust.putObject("light").put("type", "boolean");
        adjust.putObject("zoom").put("type", "number").put("minimum", 1).put("description", "1 is no zoom. The most is max_zoom in get_status.");
        ObjectNode save = ApiResponse.object();
        save.putObject("event_id").put("type", "string").put("description", "From get_status, to change that event. Leave it out to add one.");
        ArrayNode kinds = save.putObject("happens_when").put("type", "string")
                .put("description", "Needed for a new event. It cannot be changed later.").putArray("enum");
        for (EventTrigger trigger : EventTrigger.values()) {
            if (trigger != EventTrigger.UNRECOGNIZED && trigger != EventTrigger.EVENT_TRIGGER_UNSPECIFIED) kinds.add(word(trigger));
        }
        save.putObject("limit").put("type", "integer").put("minimum", 1).put("description", "For battery_low and battery_charged"
                + " in percent, battery_hot in degrees Celsius, speed_high in km/h, storage_low in free GB.");
        save.putObject("latitude").put("type", "number").put("description", "Middle of the area, for area_left and area_entered.");
        save.putObject("longitude").put("type", "number");
        save.putObject("radius_m").put("type", "integer").put("minimum", 20).put("maximum", 1_000_000);
        ObjectNode corner = save.putObject("corners").put("type", "array").put("minItems", MIN_CORNERS).put("maxItems", MAX_CORNERS)
                .put("description", "Instead of latitude, longitude and radius_m: a fence of any shape, in order around it.")
                .putObject("items").put("type", "object");
        corner.putObject("properties").putObject("latitude").put("type", "number");
        ((ObjectNode) corner.get("properties")).putObject("longitude").put("type", "number");
        corner.putArray("required").add("latitude").add("longitude");
        save.putObject("area_name").put("type", "string");
        save.putObject("alert_sound").put("type", "boolean").put("description", "The alert that people get comes with a sound.");
        save.putObject("sos_sound").put("type", "boolean").put("description", "The phone also sounds SOS for a minute. Very loud.");
        save.putObject("sos_light").put("type", "boolean").put("description", "The phone also blinks SOS for a minute.");
        save.putObject("on").put("type", "boolean");
        ObjectNode remove = ApiResponse.object();
        remove.putObject("event_id").put("type", "string").put("description", "From get_status.");
        ObjectNode photo = ApiResponse.object();
        photo.putObject("camera_id").put("type", "string").put("description", "From get_status. If left out, the first that is connected.");
        ObjectNode longSide = ApiResponse.object().put("type", "integer").put("minimum", 200).put("maximum", MAX_PICTURE)
                .put("description", "Pixels of the longer side, " + USUAL_PICTURE + " if left out. Use more only for small details.");
        photo.set("long_side", longSide);
        ObjectNode folder = ApiResponse.object();
        folder.putObject("path").put("type", "string").put("description", "From an earlier list_files. If left out, the storages of the phone.");
        ObjectNode file = ApiResponse.object();
        file.putObject("path").put("type", "string").put("description", "From list_files.");
        ObjectNode picture = file.deepCopy();
        picture.set("long_side", longSide.deepCopy());
        file.putObject("from_byte").put("type", "integer").put("minimum", 0).put("maximum", MAX_OFFSET)
                .put("description", "Where to begin, for a long file. 0 if left out.");
        ObjectNode command = ApiResponse.object();
        command.putObject("command").put("type", "string").put("maxLength", MAX_COMMAND);
        command.putObject("seconds").put("type", "integer").put("minimum", 1).put("maximum", MAX_COMMAND_S)
                .put("description", "It is stopped after this time. " + USUAL_COMMAND_S + " if left out.");
        tools = List.of(
                new Tool("get_status", "Get status", "Whether the phone is online, its battery, network, location,"
                        + " cameras, video, recording, SOS, and the events it watches for. Times are UTC.",
                        none, List.of(), false, call -> done(status(call.phone).toString())),
                new Tool("get_alerts", "Get alerts", "What the events of the phone noticed, newest first, such as a low"
                        + " battery, movement, or leaving an area. Times are UTC.", limit, List.of(), false, this::alerts),
                new Tool("wait_for_alert", "Wait for an alert", "Waits until an event of the phone notices something new and"
                        + " answers at once, or with an empty list when the time is over. Call it again to go on watching.",
                        wait, List.of(), false, this::waitForAlert),
                new Tool("get_history", "Get history", "Battery, network, signal and location over time, as readings spread"
                        + " evenly over it. Ask for a shorter time to see more detail.", history, List.of(), false, this::history),
                new Tool("get_route", "Get route", "Where the phone went, for up to 24 hours: at most " + MAX_POINTS
                        + " places in order, and about how far it was.", range, List.of(), false, this::route),
                new Tool("get_device", "Get device details", "Model, Android version, memory, storage and mobile cells of the"
                        + " phone. Memory, storage and cells only while it is online.", none, List.of(), false, this::device),
                new Tool("get_cameras", "Get cameras", "The sizes and frame rates of each camera, and which cameras can record"
                        + " together.", none, List.of(), false, call -> done(cameraDetails(call.phone).toString())),
                new Tool("get_commands", "Get commands", "What people and agents did with the phone in the last days, newest"
                        + " first, such as recordings or changed events, and how it ended.", limit, List.of(), false, this::commands),
                new Tool("start_video", "Start live video", "Starts the live video of the phone in the browser page that the user has"
                        + " open. You cannot see it yourself. What you leave out stays as the user chose it in the page.",
                        show, List.of(), true, this::startVideo),
                new Tool("change_video", "Change live video", "Changes the running video: other cameras, their layout, bitrate,"
                        + " pause, rotation or the microphone. What you leave out stays.", change, List.of(), true, this::changeVideo),
                new Tool("stop_video", "Stop live video", "Stops the live video that the user watches. Recordings go on.",
                        none, List.of(), true, this::stopVideo),
                new Tool("open_serial_device", "Open a serial device", "Connects a USB or Bluetooth serial device of the phone to"
                        + " the server, so that programs can use it. You do not get its data.", openSerial, List.of("serial_id"), true, this::openSerial),
                new Tool("close_serial_device", "Close a serial device", "Ends the connection to a serial device. Programs that use"
                        + " it lose it.", serial, List.of("serial_id"), true, this::closeSerial),
                new Tool("start_recording", "Start recording", "Records video with sound into a file on the phone, with one"
                        + " camera or several. It goes on until stop_recording.", camera, List.of(), true, this::startRecording),
                new Tool("stop_recording", "Stop recording", "Stops recordings and saves their files on the phone.",
                        stop, List.of(), true, this::stopRecording),
                new Tool("set_camera", "Set light and zoom", "Light and zoom of a camera that records or streams right now."
                        + " Both go back to normal when the camera stops.", adjust, List.of("camera_id"), true, this::setCamera),
                new Tool("start_sos", "Start SOS", "Makes the phone sound or blink SOS for up to 10 minutes, to find it or to"
                        + " call attention. It is very loud: use it only when the user asks for it.",
                        sos, List.of(), true, this::startSos),
                new Tool("stop_sos", "Stop SOS", "Stops the SOS sound and light.", none, List.of(), true,
                        call -> send(call, Request.newBuilder().setSetAlarm(SetAlarm.getDefaultInstance()), "SOS is off.")),
                new Tool("set_event", "Switch an event on or off", "Switches one of the events that the phone watches for on"
                        + " or off. People get an alert when an event that is on happens.",
                        event, List.of("event_id", "on"), true, this::setEvent),
                new Tool("save_event", "Add or change an event", "Adds something that the phone watches for, or changes it. With"
                        + " event_id, what you leave out stays as it is. People get an alert when it happens.",
                        save, List.of(), true, this::saveEvent),
                new Tool("remove_event", "Remove an event", "Removes an event for good. Those that came with the app can only"
                        + " be switched off.", remove, List.of("event_id"), true, this::removeEvent),
                new Tool("take_photo", "Take a photo", "Takes a picture with a camera of the phone and shows it to you. It also"
                        + " works while the phone streams or records. Nothing is stored.", photo, List.of(), Needs.PICTURES, true, this::takePhoto),
                new Tool("list_files", "List files", "The files and folders in a folder of the shared storage or an SD card.",
                        folder, List.of(), Needs.FILES, false, this::listFiles),
                new Tool("read_file", "Read a text file", "The text of a file, at most " + MAX_TEXT + " bytes at once.",
                        file, List.of("path"), Needs.FILES, false, this::readFile),
                new Tool("view_picture", "View a picture file", "Shows you a picture file of the phone, such as a photo or a"
                        + " screenshot, made smaller.", picture, List.of("path"), Needs.FILES, false, this::viewPicture),
                new Tool("run_command", "Run a shell command", "Runs a command in Android's shell with the rights of the app,"
                        + " which are few: no root. Each call is a new shell, and everything it started ends with it. It cannot"
                        + " ask for input. Commands are logged on the server, so never put a password in one.",
                        command, List.of("command"), Needs.SHELL, true, this::runCommand));
    }

    /** How the log names an agent: with the admin who made its link. */
    static String actor(McpStore.Link link) {
        return AGENT + link.userId();
    }

    /** The guides for what this link allows. */
    List<Skills.Skill> skills(McpStore.Link link) {
        return skills.of(link.rights());
    }

    /** Whether there is such a tool for this link. */
    boolean has(String name, McpStore.Link link) {
        return name.equals(GET_GUIDE) || (link.shared() && name.equals(LIST_PHONES)) || find(name, link.rights()).isPresent();
    }

    private Optional<Tool> find(String name, Rights rights) {
        return tools.stream().filter(tool -> tool.name.equals(name) && tool.needs.test.test(rights)).findFirst();
    }

    /** The tools in the form of {@code tools/list}, always in the same order. */
    ArrayNode list(McpStore.Link link) {
        ArrayNode result = ApiResponse.array();
        if (link.shared()) {
            describe(result.addObject(), LIST_PHONES, "List phones", "The phones that you can use, with the phone_id that"
                    + " the other tools need.", ApiResponse.object(), List.of(), false);
        }
        ObjectNode guide = ApiResponse.object();
        ArrayNode names = guide.putObject("name").put("type", "string").putArray("enum");
        StringBuilder about = new StringBuilder("How to do a task with these tools, step by step. Read the right one before you begin:");
        for (Skills.Skill skill : skills(link)) {
            names.add(skill.name());
            about.append("\n- ").append(skill.name()).append(": ").append(skill.description());
        }
        describe(result.addObject(), GET_GUIDE, "Get guide", about.toString(), guide, List.of("name"), false);
        for (Tool tool : tools) {
            if (!tool.needs.test.test(link.rights())) continue;
            ObjectNode properties = ApiResponse.object();
            List<String> required = new ArrayList<>(tool.required);
            if (link.shared()) {
                properties.putObject("phone_id").put("type", "string").put("description", "From " + LIST_PHONES + ".");
                required.addFirst("phone_id");
            }
            properties.setAll(tool.properties.deepCopy());
            describe(result.addObject(), tool.name, tool.title, tool.description, properties, required, tool.changes);
        }
        return result;
    }

    private static void describe(ObjectNode out, String name, String title, String description, ObjectNode properties,
                                 List<String> required, boolean changes) {
        out.put("name", name).put("title", title).put("description", description);
        ObjectNode schema = out.putObject("inputSchema").put("type", "object").put("additionalProperties", false);
        schema.set("properties", properties);
        if (!required.isEmpty()) required.forEach(schema.putArray("required")::add);
        out.putObject("annotations").put("readOnlyHint", !changes).put("destructiveHint", DESTRUCTIVE.contains(name)).put("openWorldHint", false);
    }

    /**
     * Runs a tool.
     *
     * @param name one that {@link #has} accepted
     * @param arguments missing or an object
     * @return what the agent gets. It fails with a {@link Failure} if the tool could not do its work
     */
    CompletableFuture<Answer> call(McpStore.Link link, String name, JsonNode arguments) {
        if (link.shared() && name.equals(LIST_PHONES)) return answer(done(phones(link).toString()));
        if (name.equals(GET_GUIDE)) {
            String wanted = arguments.path("name").asText();
            return skills(link).stream().filter(s -> s.name().equals(wanted)).findFirst().map(s -> answer(done(s.text())))
                    .orElseGet(() -> CompletableFuture.failedFuture(new Failure("There is no such guide.")));
        }
        Tool tool = find(name, link.rights()).orElseThrow();
        String deviceId;
        try {
            deviceId = phoneOf(link, arguments);
        } catch (Failure e) {
            return CompletableFuture.failedFuture(e);
        }
        // Asked again each time: what the admin who made the link may not see, the agent may not see either.
        return store.deviceOf(link.userId(), deviceId).thenCompose(device -> {
            if (device.isEmpty()) throw new Failure("This phone was removed from the server.");
            DeviceSession session = devices.session(device.get());
            return session.snapshot().thenCompose(phone ->
                    answer(tool.work.run(new Call(link, deviceId, session, phone, arguments))));
        });
    }

    private static CompletableFuture<Answer> answer(CompletableFuture<?> work) {
        return work.thenApply(result -> result instanceof Answer whole ? whole : new Answer((String) result, null));
    }

    private ArrayNode phones(McpStore.Link link) {
        ArrayNode result = ApiResponse.array();
        for (McpStore.Phone phone : link.phones()) {
            result.addObject().put("phone_id", phone.deviceId()).put("name", phone.name()).put("online", devices.online(phone.deviceId()));
        }
        return result;
    }

    /** The phone that a call is for. A shared link reaches only those that the admin chose. */
    private static String phoneOf(McpStore.Link link, JsonNode arguments) {
        if (!link.shared()) return link.phones().getFirst().deviceId();
        String wanted = arguments.path("phone_id").asText("");
        return link.phones().stream().map(McpStore.Phone::deviceId).filter(wanted::equals).findFirst()
                .orElseThrow(() -> new Failure("There is no phone with this phone_id. See " + LIST_PHONES + "."));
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
        if (phone.telemetry() != null) reading(phone.telemetry(), phone.telemetryAt(), out.putObject("reading"));
        stream(phone, out.putObject("live_video"));
        RecordingState recording = phone.state().getRecording();
        out.put("recording", word(recording.getPhase().name()));
        if (recording.hasError()) out.put("recording_error", recording.getError().getMessage());
        out.put("sos_sound", phone.online() && phone.state().getAlarm().getSound());
        out.put("sos_light", phone.online() && phone.state().getAlarm().getLight());
        ArrayNode cameras = out.putArray("cameras");
        for (Camera camera : cameras(phone)) {
            ObjectNode one = cameras.addObject().put("camera_id", camera.getCameraId()).put("name", camera.getLabel())
                    .put("connected", !camera.getDisconnected())
                    .put("recording", phone.state().getCameraRecordingsList().stream()
                            .filter(r -> r.getCameraId().equals(camera.getCameraId())).findFirst()
                            .map(CameraRecordingState::getState).map(s -> word(s.getPhase().name())).orElse("off"))
                    .put("has_light", camera.getHasLight());
            if (camera.getMaxZoom() > 1) one.put("max_zoom", rounded(camera.getMaxZoom()));
        }
        ArrayNode serial = out.putArray("serial_devices");
        for (TunnelState tunnel : phone.state().getTunnelsList()) {
            ObjectNode one = serial.addObject().put("serial_id", tunnel.getTunnelId()).put("name", tunnel.getName())
                    .put("state", phone.online() ? word(tunnel.getPhase().name()) : "unknown");
            if (tunnel.hasError()) one.put("error", tunnel.getError().getMessage());
        }
        ArrayNode rules = out.putArray("events");
        for (EventRule rule : phone.state().getEventRules().getRulesList()) {
            ObjectNode one = rules.addObject().put("event_id", rule.getRuleId())
                    .put("happens_when", word(rule.getTrigger()))
                    .put("on", rule.getEnabled());
            if (rule.getThreshold() > 0) one.put("limit" + unit(rule), rule.getThreshold());
            if (rule.hasArea()) {
                one.put("area_name", rule.getArea().getName()).put("latitude", rule.getArea().getLatitude())
                        .put("longitude", rule.getArea().getLongitude()).put("radius_m", rule.getArea().getRadiusM());
                // Of a fence, the radius is that of the circle around it.
                if (rule.getArea().getCornersCount() > 0) {
                    ArrayNode corners = one.putArray("fence_corners");
                    rule.getArea().getCornersList().forEach(c -> corners.addObject()
                            .put("latitude", c.getLatitude()).put("longitude", c.getLongitude()));
                }
            }
        }
        return out;
    }

    /** The live video. It belongs to the browser that started it, and not even other operators may change it. */
    private static void stream(Snapshot phone, ObjectNode out) {
        StreamState stream = phone.state().getStream();
        boolean watched = phone.online() && switch (stream.getPhase()) {
            case PHASE_STARTING, PHASE_WAITING_FOR_PEER, PHASE_LIVE -> true;
            default -> false;
        };
        out.put("is_watched", watched);
        if (stream.hasError()) out.put("error", stream.getError().getMessage());
        if (!watched) return;
        ArrayNode ids = out.putArray("camera_ids");
        if (stream.hasView()) stream.getView().getCameraIdsList().forEach(ids::add);
        else ids.add(stream.getVideo().getCameraId());
        out.put("width", stream.getVideo().getWidth()).put("height", stream.getVideo().getHeight())
                .put("fps", stream.getVideo().getFps()).put("paused", stream.getPaused())
                .put("rotation", stream.getRotationDegrees()).put("microphone_muted", stream.getAudioMuted())
                .put("mode", stream.getMode() == StreamMode.STREAM_MODE_WEBRTC ? WEBRTC : H264)
                .put("weak_link", stream.getPausedByLink() || stream.getLinkBitrateLimitBps() != 0);
    }

    private static ObjectNode cameraDetails(Snapshot phone) {
        ObjectNode out = ApiResponse.object();
        ArrayNode all = out.putArray("cameras");
        for (Camera camera : cameras(phone)) {
            ArrayNode sizes = all.addObject().put("camera_id", camera.getCameraId()).put("name", camera.getLabel())
                    .put("connected", !camera.getDisconnected()).put("usb", camera.getKind() == Camera.Kind.KIND_USB).putArray("sizes");
            for (VideoSize size : camera.getSizesList()) {
                size.getFpsList().forEach(sizes.addObject().put("width", size.getWidth()).put("height", size.getHeight()).putArray("fps")::add);
            }
        }
        boolean several = phone.hello().hasMultiCamera();
        out.put("recordings_at_once", several ? phone.hello().getMultiCamera().getMaxRecordings() : 1);
        if (several) {
            ArrayNode together = out.put("together_note", "Built-in cameras can run together only within one of these sets. A USB camera fits beside any.")
                    .putArray("built_in_together");
            phone.hello().getMultiCamera().getCombinationsList().forEach(set -> set.getCameraIdsList().forEach(together.addArray()::add));
        }
        return out;
    }

    private static void reading(Telemetry t, long at, ObjectNode out) {
        out.put("received_at", time(at));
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
        return events.alerts(call.deviceId, Long.MAX_VALUE, number(call, "limit", USUAL_ALERTS, MAX_ALERTS)).thenApply(PhoneTools::words);
    }

    private static String words(List<EventLog.Alert> alerts) {
        ArrayNode result = ApiResponse.array();
        for (EventLog.Alert alert : alerts) result.addObject().put("at", time(alert.timestamp())).put("message", alert.message());
        return result.toString();
    }

    /** A whole number from 1 to {@code most}, or {@code usual} if the agent gave none. */
    private static int number(Call call, String name, int usual, int most) {
        JsonNode value = call.arguments.path(name);
        if (value.isMissingNode() || value.isNull()) return usual;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1 || value.asInt() > most) {
            throw new Failure(name + " must be a whole number from 1 to " + most + ".");
        }
        return value.asInt();
    }

    private CompletableFuture<String> waitForAlert(Call call) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(number(call, "seconds", MAX_WAIT_S, MAX_WAIT_S));
        return events.alerts(call.deviceId, Long.MAX_VALUE, 1)
                .thenCompose(last -> newAlerts(call.deviceId, last.isEmpty() ? 0 : last.getFirst().id(), until));
    }

    /** Looks for alerts after the one with this id, again and again until the time (of nanoTime) is over. */
    private CompletableFuture<String> newAlerts(String deviceId, long afterId, long until) {
        return events.alerts(deviceId, Long.MAX_VALUE, USUAL_ALERTS).thenCompose(all -> {
            List<EventLog.Alert> fresh = all.stream().filter(a -> a.id() > afterId).toList();
            if (!fresh.isEmpty() || System.nanoTime() >= until) return done(words(fresh));
            return CompletableFuture.supplyAsync(() -> null, CompletableFuture.delayedExecutor(LOOK_EVERY_S, TimeUnit.SECONDS))
                    .thenCompose(nothing -> newAlerts(deviceId, afterId, until));
        });
    }

    /** From one time up to another, in ms since 1970. */
    private record Range(long from, long to) {
        static Range of(Call call) {
            long to = ms(call, "to", System.currentTimeMillis());
            long from = ms(call, "from", to - DAY_MS);
            if (from >= to) throw new Failure("from must be before to.");
            return new Range(from, to);
        }

        private static long ms(Call call, String name, long usual) {
            String text = call.arguments.path(name).asText("");
            if (text.isEmpty() || text.equals("null")) return usual;
            try {
                long ms = OffsetDateTime.parse(text).toInstant().toEpochMilli();
                if (ms < 0 || ms > System.currentTimeMillis() + DAY_MS) throw new Failure(name + " is not a time that can have readings.");
                return ms;
            } catch (DateTimeParseException | ArithmeticException e) {
                throw new Failure(name + " must be a time such as 2027-01-31T08:00:00Z.");
            }
        }
    }

    private CompletableFuture<String> history(Call call) {
        Range range = Range.of(call);
        return telemetry.sample(call.deviceId, range.from, range.to, number(call, "points", USUAL_POINTS, MAX_POINTS)).thenApply(all -> {
            ObjectNode out = ApiResponse.object().put("from", time(range.from)).put("to", time(range.to));
            if (all.isEmpty()) out.put("note", "Nothing is stored for this time. The phone was offline, or an admin switched the log off.");
            ArrayNode readings = out.putArray("readings");
            all.forEach(r -> reading(r.telemetry(), r.timestamp(), readings.addObject()));
            return out.toString();
        });
    }

    private CompletableFuture<String> route(Call call) {
        Range range = Range.of(call);
        if (range.to - range.from > DAY_MS) throw new Failure("Ask for at most 24 hours at once.");
        return way(call.deviceId, range.from, range.to, ROUTE_PARTS, new ArrayList<>()).thenApply(way -> {
            ObjectNode out = ApiResponse.object().put("from", time(range.from)).put("to", time(range.to));
            if (way.isEmpty()) out.put("note", "No location is stored for this time.");
            double meters = 0;
            for (int i = 1; i < way.size(); i++) meters += TelemetryLog.meters(way.get(i - 1), way.get(i));
            out.put("about_distance_m", Math.round(meters)).put("distance_note", "A phone that lies still seems to move a little.");
            ArrayNode places = out.putArray("places");
            int shown = Math.min(way.size(), MAX_POINTS);
            for (int i = 0; i < shown; i++) {
                // The first and the last are always among them.
                LocationPoint p = way.get(shown == 1 ? 0 : (int) ((long) i * (way.size() - 1) / (shown - 1)));
                ObjectNode one = places.addObject().put("at", time(p.timestamp())).put("latitude", p.latitude()).put("longitude", p.longitude());
                if (p.accuracyM() != null) one.put("accuracy_m", rounded(p.accuracyM()));
                if (p.speedMps() != null) one.put("speed_m_per_s", rounded(p.speedMps()));
            }
            return out.toString();
        });
    }

    /** Reads a way in parts, so that others can use the database in between. */
    private CompletableFuture<List<LocationPoint>> way(String deviceId, long from, long to, int parts, List<LocationPoint> way) {
        return telemetry.locations(deviceId, from, to, ROUTE_READINGS).thenCompose(part -> {
            way.addAll(part.locations());
            return part.hasMore() && parts > 1 ? way(deviceId, part.nextFrom(), to, parts - 1, way) : CompletableFuture.completedFuture(way);
        });
    }

    private CompletableFuture<String> device(Call call) {
        DeviceIdentity identity = call.phone.hello().getIdentity();
        ObjectNode out = ApiResponse.object().put("online", call.phone.online()).put("manufacturer", identity.getManufacturer())
                .put("model", identity.getModel()).put("android_version", identity.getAndroidVersion())
                .put("processor", identity.getProcessor()).put("sim_operator", identity.getSimOperator())
                .put("app_version", call.phone.hello().getAppVersion());
        if (!call.phone.online()) return done(out.toString());
        return call.session.deviceInfo(actor(call.link)).thenApply(answer -> {
            if (answer.isEmpty()) return out.put("note", "The phone did not answer, so memory and storage are not known.").toString();
            DeviceInfo info = answer.get();
            out.put("memory_total_mb", info.getRamTotalBytes() / 1_000_000).put("memory_free_mb", info.getRamFreeBytes() / 1_000_000);
            ArrayNode storage = out.putArray("storage");
            info.getStorageList().forEach(s -> storage.addObject().put("name", s.getLabel())
                    .put("total_gb", rounded(s.getTotalBytes() / 1e9)).put("free_gb", rounded(s.getFreeBytes() / 1e9)));
            ArrayNode cells = out.putArray("cells");
            info.getCellsList().forEach(c -> {
                ObjectNode one = cells.addObject().put("in_use", c.getServing()).put("technology", c.getTechnology());
                c.getMetricsMap().forEach(one::put);
            });
            return out.toString();
        });
    }

    private CompletableFuture<String> commands(Call call) {
        int limit = number(call, "limit", USUAL_ALERTS, MAX_ALERTS);
        return events.commands(call.deviceId, 0, Long.MAX_VALUE, Long.MAX_VALUE, 1000).thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            all.stream().filter(c -> SHOWN_COMMANDS.contains(c.command())).limit(limit).forEach(c -> result.addObject()
                    .put("at", time(c.timestamp())).put("command", c.command()).put("settings", c.detail())
                    .put("by", c.userId() != null && c.userId().startsWith(AGENT) ? "agent" : "person")
                    .put("result", c.result() == null ? "no answer" : c.result()));
            return result.toString();
        });
    }

    /** Makes a property a choice of words. */
    private static void words(ObjectNode property, String... choices) {
        ArrayNode all = property.put("type", "string").putArray("enum");
        for (String choice : choices) all.add(choice);
    }

    // ---- Live video ----

    /**
     * Video needs a browser, so a page of the admin who made the link is asked to start it. Then it waits until the
     * phone says how that went.
     */
    private CompletableFuture<String> startVideo(Call call) {
        JsonNode in = call.arguments;
        if (isStreaming(call.phone)) {
            return ownVideo(call).thenCompose(nothing -> {
                for (String name : List.of("mode", "width", "height", "fps", "sound")) {
                    if (in.hasNonNull(name)) throw new Failure("The video already runs. To set " + name + ", call stop_video first.");
                }
                return in.hasNonNull("camera_ids") || in.hasNonNull("layout") || in.hasNonNull("bitrate_kbps") ? changeVideo(call)
                        : done("The video already runs.");
            });
        }
        ShowVideo.Builder wish = ShowVideo.newBuilder().setOn(true);
        String mode = in.path("mode").asText("");
        switch (in.hasNonNull("mode") ? mode : "") {
            case "" -> { }
            case WEBRTC -> wish.setMode(StreamMode.STREAM_MODE_WEBRTC);
            case H264 -> wish.setMode(StreamMode.STREAM_MODE_H264_UDP);
            case H264_HIGH -> wish.setMode(StreamMode.STREAM_MODE_H264_UDP).setHighFrameRate(true);
            default -> throw new Failure("There is no such mode.");
        }
        if (wish.getHighFrameRate() && !List.of("off", "failed", "unspecified").contains(word(call.phone.state().getRecording().getPhase().name()))) {
            throw new Failure("The phone records now. At a high frame rate it can stream or record, not both.");
        }
        if (in.hasNonNull("camera_ids")) wish.setView(view(call, wish.getHighFrameRate() ? 1 : viewCameras(call)));
        else if (in.hasNonNull("layout")) throw new Failure("Give camera_ids together with layout.");
        if (in.hasNonNull("width") != in.hasNonNull("height")) throw new Failure("Give width and height together.");
        VideoConfig.Builder video = VideoConfig.newBuilder();
        if (in.hasNonNull("width")) video.setWidth(number(call, "width", 1, 100_000)).setHeight(number(call, "height", 1, 100_000));
        if (in.hasNonNull("fps")) video.setFps(number(call, "fps", 1, 1000));
        if (in.hasNonNull("bitrate_kbps")) video.setBitrateBps(number(call, "bitrate_kbps", 1, 100_000) * 1000);
        wish.setVideo(video);
        if (in.hasNonNull("sound")) wish.setAudio(flag(in, "sound"));
        StreamState before = call.phone.state().getStream();
        return show(call, wish.build()).thenCompose(nothing -> follow(call, VIDEO_START_S, now -> {
            StreamState stream = now.state().getStream();
            if (stream.getPhase() == StreamState.Phase.PHASE_FAILED && !stream.equals(before)) {
                throw new Failure("The video did not start. " + stream.getError().getMessage());
            }
            return stream.getPhase() == StreamState.Phase.PHASE_LIVE ? "The video runs in the page of the user: " + shown(now) + "." : null;
        }, "The page did not start the video in time. It says why. If it says nothing, it may be an old page: ask the user to reload it."));
    }

    private CompletableFuture<String> stopVideo(Call call) {
        if (!isStreaming(call.phone)) return done("No video runs.");
        return ownVideo(call).thenCompose(nothing -> show(call, ShowVideo.getDefaultInstance()))
                .thenCompose(nothing -> follow(call, VIDEO_STOP_S, now -> isStreaming(now) ? null : "The video is stopped.",
                        "The video still runs. Ask the user to press Stop in the page."));
    }

    private CompletableFuture<String> changeVideo(Call call) {
        JsonNode in = call.arguments;
        if (call.phone.state().getStream().getPhase() != StreamState.Phase.PHASE_LIVE || !call.phone.online()) {
            throw new Failure("No video runs. Call start_video.");
        }
        UpdateStream.Builder update = UpdateStream.newBuilder();
        boolean several = call.phone.hello().hasMultiCamera();
        if (in.hasNonNull("camera_ids") || in.hasNonNull("layout")) {
            if (several) update.setView(view(call, viewCameras(call)));
            else update.setCameraId(view(call, 1).getCameraIds(0));
        }
        if (in.hasNonNull("bitrate_kbps")) update.setBitrateBps(number(call, "bitrate_kbps", 1, 100_000) * 1000);
        if (in.hasNonNull("paused")) update.setPaused(flag(in, "paused"));
        if (in.hasNonNull("microphone")) update.setAudioMuted(!flag(in, "microphone"));
        if (in.hasNonNull("rotation")) {
            int degrees = in.get("rotation").asInt(-1);
            if (!List.of(0, 90, 180, 270).contains(degrees)) throw new Failure("rotation must be 0, 90, 180 or 270.");
            update.setRotationDegrees(degrees);
        }
        if (update.build().equals(UpdateStream.getDefaultInstance())) throw new Failure("Say what to change.");
        return ownVideo(call).thenCompose(nothing -> call.session.updateStream(call.link.userId(), actor(call.link), update.build()))
                .thenApply(problem -> {
                    if (problem.isPresent()) throw new Failure(problem.get());
                    return "The video is changed.";
                });
    }

    private static boolean isStreaming(Snapshot phone) {
        return phone.online() && switch (phone.state().getStream().getPhase()) {
            case PHASE_STARTING, PHASE_WAITING_FOR_PEER, PHASE_LIVE, PHASE_STOPPING -> true;
            default -> false;
        };
    }

    /** Fails if the running video is that of another person. */
    private static CompletableFuture<Void> ownVideo(Call call) {
        return call.session.isStreamOf(call.link.userId()).thenAccept(own -> {
            if (!own) throw new Failure("Somebody else watches the video of this phone. Only that person can change or stop it.");
        });
    }

    private static CompletableFuture<Void> show(Call call, ShowVideo wish) {
        return call.session.showVideo(call.link.userId(), actor(call.link), wish).thenAccept(problem -> {
            if (problem.isPresent()) throw new Failure(problem.get());
        });
    }

    /** Looks at the phone again and again until {@code answer} gives one. It gives null to go on. */
    private static CompletableFuture<String> follow(Call call, int seconds, Function<Snapshot, String> answer, String tooLate) {
        return follow(call, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds), answer, tooLate);
    }

    private static CompletableFuture<String> follow(Call call, long until, Function<Snapshot, String> answer, String tooLate) {
        return call.session.snapshot().thenCompose(now -> {
            String text = answer.apply(now);
            if (text != null) return done(text);
            if (System.nanoTime() >= until) throw new Failure(tooLate);
            return CompletableFuture.supplyAsync(() -> null, CompletableFuture.delayedExecutor(VIDEO_LOOK_MS, TimeUnit.MILLISECONDS))
                    .thenCompose(nothing -> follow(call, until, answer, tooLate));
        });
    }

    /** What the phone shows now, which can differ from what was asked. */
    private static String shown(Snapshot phone) {
        StreamState stream = phone.state().getStream();
        List<String> ids = stream.hasView() ? stream.getView().getCameraIdsList() : List.of(stream.getVideo().getCameraId());
        String names = ids.stream().map(id -> cameras(phone).stream().filter(c -> c.getCameraId().equals(id)).findFirst()
                .map(Camera::getLabel).orElse(id)).collect(Collectors.joining(", "));
        return names + " in " + stream.getVideo().getWidth() + "x" + stream.getVideo().getHeight() + " at " + stream.getVideo().getFps() + " fps";
    }

    private static int viewCameras(Call call) {
        return call.phone.hello().hasMultiCamera() ? Math.max(1, call.phone.hello().getMultiCamera().getMaxViewCameras()) : 1;
    }

    /** The cameras and layout that were asked for. Where one of them is missing, it stays as it is now. */
    private static CameraView view(Call call, int most) {
        JsonNode in = call.arguments;
        CameraView.Builder view = call.phone.state().getStream().getView().toBuilder();
        if (in.hasNonNull("camera_ids")) {
            view.clearCameraIds();
            for (JsonNode id : in.get("camera_ids")) {
                Camera camera = camera(call, id.asText());
                if (camera.getDisconnected()) throw new Failure("The camera \"" + camera.getLabel() + "\" is unplugged.");
                if (!view.getCameraIdsList().contains(camera.getCameraId())) view.addCameraIds(camera.getCameraId());
            }
        }
        if (view.getCameraIdsCount() == 0) throw new Failure("camera_ids is empty.");
        if (view.getCameraIdsCount() > most) throw new Failure("The picture can have at most " + most + (most == 1 ? " camera." : " cameras."));
        if (in.hasNonNull("layout")) {
            view.setLayout(switch (in.get("layout").asText()) {
                case "equal" -> ViewLayout.VIEW_LAYOUT_EQUAL;
                case "one_large" -> ViewLayout.VIEW_LAYOUT_ONE_LARGE;
                case "side_by_side" -> ViewLayout.VIEW_LAYOUT_SIDE_BY_SIDE;
                default -> throw new Failure("There is no such layout.");
            });
        }
        return view.build();
    }

    // ---- Serial devices ----

    private CompletableFuture<String> openSerial(Call call) {
        StartTunnel.Builder start = StartTunnel.newBuilder().setTunnelId(serial(call));
        if (call.arguments.hasNonNull("path")) {
            start.setTransport(switch (call.arguments.get("path").asText()) {
                case "auto" -> TunnelTransport.TUNNEL_TRANSPORT_AUTO;
                case "websocket" -> TunnelTransport.TUNNEL_TRANSPORT_WEBSOCKET;
                case "udp" -> TunnelTransport.TUNNEL_TRANSPORT_UDP;
                case "udp_turn" -> TunnelTransport.TUNNEL_TRANSPORT_UDP_TURN;
                default -> throw new Failure("There is no such path.");
            });
        }
        return send(call, Request.newBuilder().setStartTunnel(start), "The serial device is open.");
    }

    private CompletableFuture<String> closeSerial(Call call) {
        return send(call, Request.newBuilder().setStopTunnel(StopTunnel.newBuilder().setTunnelId(serial(call))), "The serial device is closed.");
    }

    private static String serial(Call call) {
        String id = call.arguments.path("serial_id").asText("");
        return call.phone.state().getTunnelsList().stream().map(TunnelState::getTunnelId).filter(id::equals).findFirst()
                .orElseThrow(() -> new Failure("There is no such serial device. See get_status."));
    }

    // ---- Control ----

    private CompletableFuture<String> startRecording(Call call) {
        JsonNode in = call.arguments;
        List<Camera> wanted = new ArrayList<>();
        for (JsonNode id : in.path("camera_ids")) {
            Camera camera = camera(call, id.asText());
            if (!wanted.contains(camera)) wanted.add(camera);
        }
        if (wanted.isEmpty()) {
            wanted.add(cameras(call.phone).stream().filter(c -> !c.getDisconnected()).findFirst()
                    .orElseThrow(() -> new Failure("The phone has no camera.")));
        }
        boolean sound = !in.hasNonNull("sound") || flag(in, "sound");
        List<VideoConfig> videos = wanted.stream().map(c -> video(call, c)).toList();
        StartRecording.Builder start = StartRecording.newBuilder().setMode(StreamMode.STREAM_MODE_WEBRTC);
        if (call.phone.hello().hasMultiCamera()) {
            // Only one recording at a time can have the sound of the microphone.
            boolean taken = call.phone.state().getCameraRecordingsList().stream().anyMatch(r -> r.getWaitingForCamera()
                    || r.getState().getPhase() == RecordingState.Phase.PHASE_ON);
            for (int i = 0; i < videos.size(); i++) {
                start.addCameras(CameraRecording.newBuilder().setVideo(videos.get(i)).setAudio(sound && !taken && i == 0));
            }
        } else if (videos.size() > 1) {
            throw new Failure("This phone uses one camera at a time.");
        } else {
            start.setVideo(videos.getFirst()).setAudio(sound);
        }
        String names = IntStream.range(0, videos.size()).mapToObj(i -> "\"" + wanted.get(i).getLabel() + "\" in "
                + videos.get(i).getWidth() + "x" + videos.get(i).getHeight() + " at " + videos.get(i).getFps() + " fps")
                .collect(Collectors.joining(", "));
        return send(call, Request.newBuilder().setStartRecording(start), "Recording with " + names + ". Check get_status to see that it runs.");
    }

    /** The video that the agent asked for, or the usual one where it left something out. */
    private static VideoConfig video(Call call, Camera camera) {
        JsonNode in = call.arguments;
        VideoConfig.Builder video = recordingVideo(camera).toBuilder();
        if (in.hasNonNull("width") != in.hasNonNull("height")) throw new Failure("Give width and height together.");
        if (in.hasNonNull("width")) {
            int width = number(call, "width", 1, 100_000);
            int height = number(call, "height", 1, 100_000);
            VideoSize size = camera.getSizesList().stream().filter(s -> s.getWidth() == width && s.getHeight() == height).findFirst()
                    .orElseThrow(() -> new Failure("The camera \"" + camera.getLabel() + "\" does not have this size. See get_cameras."));
            video.setWidth(width).setHeight(height).setFps(rate(size));
        }
        if (in.hasNonNull("fps")) {
            int fps = number(call, "fps", 1, 1000);
            if (camera.getSizesList().stream().noneMatch(s -> s.getWidth() == video.getWidth() && s.getHeight() == video.getHeight()
                    && s.getFpsList().contains(fps))) {
                throw new Failure("The camera \"" + camera.getLabel() + "\" cannot do this fps in this size. See get_cameras.");
            }
            video.setFps(fps);
        }
        if (in.hasNonNull("bitrate_kbps")) video.setBitrateBps(number(call, "bitrate_kbps", 1, 100_000) * 1000);
        return video.build();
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
        EventRule rule = rule(call, id);
        return send(call, Request.newBuilder().setSaveEventRule(SaveEventRule.newBuilder()
                .setRule(rule.toBuilder().setEnabled(on.asBoolean()))), "The event is " + (on.asBoolean() ? "on." : "off."));
    }

    private static EventRule rule(Call call, String id) {
        return call.phone.state().getEventRules().getRulesList().stream().filter(r -> r.getRuleId().equals(id))
                .findFirst().orElseThrow(() -> new Failure("There is no such event. See get_status."));
    }

    private CompletableFuture<String> saveEvent(Call call) {
        JsonNode in = call.arguments;
        String id = in.path("event_id").asText("");
        EventRule.Builder rule;
        if (id.isEmpty()) {
            EventTrigger trigger = call.phone.hello().getEventSupport().getTriggersList().stream()
                    .filter(t -> t != EventTrigger.UNRECOGNIZED && word(t).equals(in.path("happens_when").asText())).findFirst()
                    .orElseThrow(() -> new Failure("happens_when is missing, or this phone cannot watch for it."));
            rule = EventRule.newBuilder().setRuleId("agent-" + Tokens.random(6)).setTrigger(trigger).setEnabled(true);
        } else {
            rule = rule(call, id).toBuilder();
            if (in.hasNonNull("happens_when") && !in.get("happens_when").asText().equals(word(rule.getTrigger()))) {
                throw new Failure("happens_when cannot be changed. Add a new event instead.");
            }
        }
        if (in.hasNonNull("limit")) rule.setThreshold(number(call, "limit", 1, 1000));
        boolean hasArea = rule.getTrigger() == EventTrigger.EVENT_TRIGGER_AREA_LEFT || rule.getTrigger() == EventTrigger.EVENT_TRIGGER_AREA_ENTERED;
        if (hasArea) area(call, rule);
        else if (!unit(rule.build()).isEmpty() && rule.getThreshold() == 0) throw new Failure("limit is missing.");
        if (in.hasNonNull("alert_sound")) rule.setAlertSound(flag(in, "alert_sound"));
        if (in.hasNonNull("sos_sound")) rule.setAlarmSound(flag(in, "sos_sound"));
        if (in.hasNonNull("sos_light")) rule.setAlarmLight(flag(in, "sos_light"));
        if (in.hasNonNull("on")) rule.setEnabled(flag(in, "on"));
        return send(call, Request.newBuilder().setSaveEventRule(SaveEventRule.newBuilder().setRule(rule)),
                "The event is saved. Its event_id is " + rule.getRuleId() + ".");
    }

    /** Takes over the fields of the area that the agent gave. A new place or size makes a fence a circle. */
    private static void area(Call call, EventRule.Builder rule) {
        JsonNode in = call.arguments;
        if (in.hasNonNull("corners")) {
            fence(call, rule);
            return;
        }
        EventArea.Builder area = rule.getAreaBuilder();
        if (in.hasNonNull("latitude") != in.hasNonNull("longitude")) throw new Failure("Give latitude and longitude together.");
        if (in.hasNonNull("latitude")) {
            double latitude = in.get("latitude").asDouble(Double.NaN);
            double longitude = in.get("longitude").asDouble(Double.NaN);
            if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) throw new Failure("latitude or longitude is not valid.");
            area.setLatitude(latitude).setLongitude(longitude).clearCorners();
        } else if (!rule.hasArea() || area.getRadiusM() == 0) {
            throw new Failure("This event needs latitude, longitude and radius_m.");
        }
        if (in.hasNonNull("radius_m")) area.setRadiusM(number(call, "radius_m", 1, 1_000_000)).clearCorners();
        if (area.getRadiusM() < 20) throw new Failure("radius_m must be at least 20.");
        if (in.hasNonNull("area_name")) area.setName(TextUtils.clean(in.get("area_name").asText(), 60));
    }

    /** Sets a fence. Its middle and radius are the circle that holds it, as in {@code web/src/core/area.js}. */
    private static void fence(Call call, EventRule.Builder rule) {
        JsonNode in = call.arguments;
        if (!call.phone.hello().getEventSupport().getAreaCorners()) throw new Failure("The app on this phone knows only circles. Update it, or give radius_m.");
        for (String name : List.of("latitude", "longitude", "radius_m")) {
            if (in.hasNonNull(name)) throw new Failure("Give corners, or latitude, longitude and radius_m, not both.");
        }
        JsonNode corners = in.get("corners");
        if (!corners.isArray() || corners.size() < MIN_CORNERS || corners.size() > MAX_CORNERS) {
            throw new Failure("A fence has " + MIN_CORNERS + " to " + MAX_CORNERS + " corners.");
        }
        EventArea.Builder area = rule.getAreaBuilder().clearCorners();
        double first = corners.get(0).path("longitude").asDouble(Double.NaN);
        double latitudes = 0;
        double easts = 0;
        for (JsonNode corner : corners) {
            double latitude = corner.path("latitude").asDouble(Double.NaN);
            double longitude = corner.path("longitude").asDouble(Double.NaN);
            if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) throw new Failure("A corner is not valid.");
            area.addCorners(EventPoint.newBuilder().setLatitude(latitude).setLongitude(longitude));
            latitudes += latitude;
            easts += Math.IEEEremainder(longitude - first, 360);  // also across the 180th meridian
        }
        double middle = latitudes / corners.size();
        double longitude = Math.IEEEremainder(first + easts / corners.size(), 360);
        double reach = area.getCornersList().stream().mapToDouble(c -> METERS_PER_DEGREE * Math.hypot(c.getLatitude() - middle,
                Math.IEEEremainder(c.getLongitude() - longitude, 360) * Math.cos(Math.toRadians(middle)))).max().orElseThrow();
        if (reach < 20 || reach > 1_000_000) throw new Failure("The fence is too small or too large.");
        area.setLatitude(middle).setLongitude(longitude).setRadiusM((int) Math.ceil(reach));
        if (in.hasNonNull("area_name")) area.setName(TextUtils.clean(in.get("area_name").asText(), 60));
    }

    private static boolean flag(JsonNode in, String name) {
        if (!in.get(name).isBoolean()) throw new Failure(name + " must be true or false.");
        return in.get(name).booleanValue();
    }

    private CompletableFuture<String> removeEvent(Call call) {
        EventRule rule = rule(call, call.arguments.path("event_id").asText(""));
        if (rule.getBuiltIn()) throw new Failure("This event came with the app. Switch it off with set_event.");
        return send(call, Request.newBuilder().setRemoveEventRule(RemoveEventRule.newBuilder().setRuleId(rule.getRuleId())), "The event is removed.");
    }

    private CompletableFuture<String> stopRecording(Call call) {
        StopRecording.Builder stop = StopRecording.newBuilder();
        String id = call.arguments.path("camera_id").asText("");
        // A phone with one camera at a time has one recording, and ignores the id.
        if (!id.isEmpty()) stop.addCameraIds(camera(call, id).getCameraId());
        return send(call, Request.newBuilder().setStopRecording(stop), "The recording stops.");
    }

    private static Camera camera(Call call, String id) {
        return cameras(call.phone).stream().filter(c -> c.getCameraId().equals(id)).findFirst()
                .orElseThrow(() -> new Failure("There is no such camera. See get_status."));
    }

    private CompletableFuture<String> setCamera(Call call) {
        JsonNode in = call.arguments;
        Camera camera = camera(call, in.path("camera_id").asText(""));
        AdjustCamera.Builder adjust = AdjustCamera.newBuilder().setCameraId(camera.getCameraId());
        if (in.hasNonNull("light")) {
            if (!camera.getHasLight()) throw new Failure("This camera has no light.");
            adjust.setLight(flag(in, "light"));
        }
        if (in.hasNonNull("zoom")) {
            double zoom = in.get("zoom").asDouble();
            if (!(camera.getMaxZoom() > 1)) throw new Failure("This camera cannot zoom.");
            if (!(zoom >= 1 && zoom <= camera.getMaxZoom())) throw new Failure("zoom must be from 1 to " + camera.getMaxZoom() + ".");
            adjust.setZoom((float) zoom);
        }
        if (!adjust.hasLight() && !adjust.hasZoom()) throw new Failure("Give light or zoom.");
        return send(call, Request.newBuilder().setAdjustCamera(adjust), "The camera is set.");
    }

    // ---- Pictures, files and shell ----

    private CompletableFuture<Answer> takePhoto(Call call) {
        requirePictures(call);
        String id = call.arguments.path("camera_id").asText("");
        Camera camera = id.isEmpty() ? cameras(call.phone).stream().filter(c -> !c.getDisconnected()).findFirst()
                .orElseThrow(() -> new Failure("The phone has no camera.")) : camera(call, id);
        return access.photo(call.session, call.deviceId, actor(call.link), camera.getCameraId(), longSide(call))
                .thenApply(photo -> new Answer("Taken now with the camera \"" + camera.getLabel() + "\".", photo.bytes()));
    }

    private static void requirePictures(Call call) {
        if (!call.phone.online()) throw new Failure("The phone is offline.");
        if (!call.phone.hello().getPictures()) throw new Failure("The app on this phone is too old for pictures. Update it.");
    }

    private static int longSide(Call call) {
        return Math.max(200, number(call, "long_side", USUAL_PICTURE, MAX_PICTURE));
    }

    private static String path(Call call) {
        String path = call.arguments.path("path").asText("");
        if (path.isEmpty()) throw new Failure("path is missing. See list_files.");
        return path;
    }

    private CompletableFuture<String> listFiles(Call call) {
        return access.folder(call.session, call.deviceId, actor(call.link), call.arguments.path("path").asText("")).thenApply(folder -> {
            ObjectNode out = ApiResponse.object();
            if (!folder.complete()) out.put("note", "There are more entries than are shown here.");
            ArrayNode entries = out.putArray("entries");
            folder.entries().stream().sorted(Comparator.comparing((FolderEntry e) -> !e.getIsFolder())
                    .thenComparing(FolderEntry::getModifiedAtMs, Comparator.reverseOrder())).forEach(e -> {
                ObjectNode one = entries.addObject().put("name", e.getName()).put("path", e.getPath()).put("is_folder", e.getIsFolder());
                if (!e.getIsFolder()) one.put("size_bytes", e.getSizeBytes());
                if (e.getModifiedAtMs() > 0) one.put("modified_at", time(e.getModifiedAtMs()));
            });
            return out.toString();
        });
    }

    private CompletableFuture<String> readFile(Call call) {
        JsonNode from = call.arguments.path("from_byte");
        int start = from.isMissingNode() || from.isNull() || from.asInt(-1) == 0 ? 0 : number(call, "from_byte", 0, MAX_OFFSET);
        return access.file(call.session, call.deviceId, actor(call.link), path(call), start, MAX_TEXT).thenApply(file -> {
            byte[] bytes = file.bytes();
            if (file.size() < 0) throw new Failure("This is a folder. Use list_files.");
            for (byte b : bytes) if (b == 0) throw new Failure("This is not a text file. Use view_picture for a picture.");
            ObjectNode out = ApiResponse.object().put("name", file.name()).put("size_bytes", file.size());
            if (start + bytes.length < file.size()) out.put("next_from_byte", start + bytes.length);
            return out.put("text", new String(bytes, StandardCharsets.UTF_8)).toString();
        });
    }

    private CompletableFuture<Answer> viewPicture(Call call) {
        requirePictures(call);
        return access.pictureFile(call.session, call.deviceId, actor(call.link), path(call), longSide(call))
                .thenApply(picture -> new Answer(picture.name(), picture.bytes()));
    }

    private CompletableFuture<String> runCommand(Call call) {
        String command = call.arguments.path("command").asText("").strip();
        if (command.isEmpty() || command.length() > MAX_COMMAND) throw new Failure("command must have 1 to " + MAX_COMMAND + " characters.");
        if (command.chars().anyMatch(c -> c < ' ' && c != '\n' && c != '\t')) throw new Failure("command has characters that cannot be typed.");
        int seconds = number(call, "seconds", USUAL_COMMAND_S, MAX_COMMAND_S);
        return access.run(call.session, call.deviceId, actor(call.link), command, seconds).thenApply(result -> {
            ObjectNode out = ApiResponse.object();
            if (result.exitCode() != null) out.put("exit_code", result.exitCode());
            else out.put("note", result.cut() ? "It printed too much and was stopped." : "It did not end in time and was stopped.");
            return out.put("output", result.text()).toString();
        });
    }

    // ---- Words ----

    private static String word(EventTrigger trigger) {
        return trigger.name().replace("EVENT_TRIGGER_", "").toLowerCase(Locale.ROOT);
    }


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
