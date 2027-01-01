# android/ (USSOI phone app)

One `:app` module, 100% Java, XML views. A foreground service logs in to the ground station, keeps one control WebSocket open, and runs camera, recording, telemetry and serial tunnels on request.

- Repo-wide rules are in `../CLAUDE.md`. Read `../proto/README.md` before changing anything sent over the network.
- Java paths below are relative to `app/src/main/java/com/github/nikipo/ussoi/`.

## Build and test

Run from `android/`, and open `android/` (not the repo root) in Android Studio.

```bash
./gradlew assembleDebug        # debug APK
./gradlew testDebugUnitTest    # JVM tests, no device needed
./gradlew lintDebug            # must stay at 0 errors
./gradlew installDebug         # install on a connected device
./gradlew assembleRelease      # unsigned, unless ANDROID_KEYSTORE_FILE and the others are set; see documentation/release.md
doxygen                        # website of the code comments, in build/docs/html
```

- min / target / compile SDK: 24 / 36 / 36. Java 11 source, AGP 8.13.2, Gradle wrapper 8.13. No Kotlin sources.
- `local.properties` with `sdk.dir` is required and gitignored.
- Gradle's build cache and configuration cache are on.
- Protobuf classes (`ussoi.v1.*`, javalite) are generated from `../proto` at build time. Do not commit them.
- **The versions come from `../proto/version.properties`** when the app is built (`versionCode` = major*10000 + minor*100 + patch). Code reads `BuildConfig.VERSION_NAME` and `control/Protocol.VERSION`. What they mean: "Versions" in `../proto/README.md`.
- **What the phone has stored must stay readable after an update.** Never change the meaning or type of a key in `Settings`: use a new key. Never store the name of a constant from the code.
- Minify is off. Turning R8 on will need keep rules for libwebrtc and protobuf-lite, and will drop the unused parts of Bouncy Castle (1.5 MB).
- `VersionChecker` compares with the GitHub releases of this repo. Tag app releases `x.y.z`, for example `3.1.0`; tags starting with `server-` and prereleases are skipped.

## Map

| Path | Contents |
|---|---|
| `UssoiApp` | starts logging |
| `ui/` | `MainActivity` (setup while stopped, `StatusView` while running), `ServerPicker`, `SettingsActivity` with the two dialogs that add tunnels, `SetupIssues` (what needs attention), `ServerDiscoveryViewModel` (keeps the search while the phone is rotated), `WakeActivity` (see "Android specifics") |
| `service/` | `UssoiService` (foreground service, one `Session`), `ServiceRestartReceiver` (starts it again after a reboot, an update or a kill), `ForegroundTypes`, notification, `SessionStatus` (what the UI shows) |
| `control/` | `Session` joins everything of one start-to-stop run. `ConnectionFsm`, `LoginClient`, `SealedBox` (encrypts the login, opens the ICE servers of a stream), `RequestRouter`, `Outbox` (sends, and keeps what must survive a lost connection), `SignalReplayBuffer` (ICE candidates to send again), `LinkCongestionController` (makes video give way on a weak link), `Backoff`, `ControlThread` |
| `network/` | `ServerDiscovery` (servers on the Wi-Fi, over mDNS), `ServerListItem` (the list the user sees), `ServerSocket`, `ServerAddress`, close codes, network change watcher, version check |
| `media/` | `MediaController` is all the rest of the app knows about video; `DefaultMediaController` implements it. `PictureTaker` takes single pictures for AI agents |
| `media/camera/` | `Cameras` (all cameras in use), one `CameraEngine` for each (the only class that opens one), `CameraScheduler` (which camera closes for another), `CameraPlan` (how stream and recording share one), `CameraCatalog` (the list, also of USB cameras that come and go; the rest asks it through `CameraInfo`) |
| `media/stream/` | `StreamFsm`, `StreamService`, `PeerSession`, one `VideoPath` per mode (`WebRtcPath`, `H264UdpPath`), encoder and packets. For several cameras: `StreamRules` (what is allowed), `ViewCameras` (which run), `PictureComposer` with `PictureLayout` (one picture of all), `PhoneHeat` |
| `media/record/` | `RecordingService` (all recordings), and for each camera a `RecordingFsm` and a `Recorder` (MediaRecorder, MP4 parts) |
| `tunnel/` | `TunnelManager`, `Tunnel`, `TunnelFsm`, `TunnelAttempt`, `UsbLink`, `BluetoothLink`. `SwitchedConnection` carries the bytes over UDP and WebSocket, `SwitchedStream` decides between them, `WebRtcUdpPaths` makes the UDP ones |
| `shell/` | Remote shell: `ShellManager` (one at a time, only if allowed), `ShellSession` (joins shell and socket), `ShellProcess` (the terminal, behind the interface `Terminal`), `LowPrioritySocketFactory` (low priority). `com.termux.terminal.Pty` opens the native calls of Termux's terminal library, because an app cannot make a terminal in Java |
| `browse/` | Files, messages, calls, notifications and contacts for an admin: `BrowseManager` (the session and the downloads), `BrowseSession` (one session), `PhoneSource` with a reader for each kind, `SharedFiles` (which paths are open), `DownloadSession`, `DownloadBody` (a file, or a folder as ZIP), `DownloadThrottle`, `NotificationListener` and `NotificationHistory` |
| `events/` | Rules for what the phone watches, and SOS: `EventMonitor` joins `EventRuleBook` (checks and keeps them), `EventEvaluator` (when one fires), `AreaMath` (inside or outside of a circle or fence, as in `web/src/core/area.js`), `MotionDetector` and `SosAlarm`. It also watches while offline |
| `system/` | telemetry readers, device details, runtime permissions |
| `storage/` | `Settings` (encrypted preferences), `Switch` (a yes or no of them kept in memory, because decrypting is slow; its key must be written nowhere else), `StorageFolder` (folder the user chose) |
| `logging/` | `AppLog` to logcat and rotating files |

## How a run works

1. `MainActivity` starts `UssoiService`, which creates one `Session` from a `SessionConfig`. Settings changed later apply to the next session, so the UI locks them while running.
2. `ConnectionFsm` logs in over HTTP, then opens the control socket.
3. On `ONLINE` the session makes a new key pair, which lives in memory until the connection ends, and sends `DeviceHello` with the public key, the full `DeviceState`, events kept while offline (at most 20) and telemetry every 2 s. A reading is left out while older messages still wait in the queue.
4. `RequestRouter` passes each request to media or tunnels and sends exactly one answer. For `start_stream` it first opens `sealed_ice_servers` with that key and the request id. If this fails, it answers with an error and nothing opens.
5. Every change of stream, recording or tunnels sends a complete new `DeviceState`.
6. Stop: `STOPPING`, release media and tunnels (limit 8 s, or 30 s while a recording is being finished), `STOPPED`, then the service ends. A start during a stop runs afterwards.

A lost connection does not stop recording, tunnels or a running stream. Streams end through ICE or `PeerDisconnected`. ICE candidates of the running stream are sent again after a reconnect (`SignalReplayBuffer`), because a network change makes new ones just when the control socket breaks.

## State machines

Each is a plain class without Android code. Work is done through an `Effects` or `Actions` interface, so tests can drive it. Every transition is logged with its reason and, where there is one, the request id.

**Connection** (`control/ConnectionFsm`)

```
IDLE -> AUTHENTICATING -> CONNECTING -> ONLINE
AUTHENTICATING, CONNECTING, ONLINE -> BACKOFF        connection lost or failed; 1 to 30 s, then again
ONLINE -> AUTHENTICATING                             4401 or 4404 after the server's greeting
AUTHENTICATING, CONNECTING, ONLINE -> BACKOFF        version does not fit (426, 4426); every minute
AUTHENTICATING, CONNECTING, ONLINE -> REJECTED       wrong password, or replaced (4409)
any -> STOPPING -> STOPPED
```

- `REJECTED` never retries by itself: the service stops and shows why. If a recording runs, only stream and tunnels end; the service stops when the recording ends or the user presses Stop.
- `LoginClient` must not let OkHttp resend a request: a challenge works once, so a resent login gets a 503.
- OkHttp also marks a call as cancelled when its time limit passes, so `isCanceled()` does not mean that the app cancelled it.
- The token is kept between attempts and dropped when the server refuses it.
- A change of the default network starts a new attempt at once, and moves open tunnels to the new network.
- Tunnels open only after the server's greeting, because it says whether the server can take UDP.
- Backoff restarts from the beginning only after the server's greeting, not when the socket opens.

**Stream** (`media/stream/StreamFsm`)

```
OFF -> STARTING -> WAITING_FOR_PEER -> LIVE
STARTING, WAITING_FOR_PEER, LIVE -> STOPPING -> OFF or FAILED
```

- `start_stream` is answered on reaching `WAITING_FOR_PEER`. No connection within 15 s, or 10 s of `disconnected`, ends in `FAILED` with `NO_UDP_PATH`.
- One owner (peer id). Others get `BUSY`; `take_over` tears down first and then starts the new owner's stream.
- `OFF` and `FAILED` mean that nothing is left open.

**Recording** (`media/record/RecordingFsm`, one per camera that records)

```
OFF -> STARTING -> ON -> STOPPING -> OFF or FAILED
ON -> WAITING -> STARTING                            the camera was unplugged, and is back
```

- It knows nothing about the stream or the network. `stop_recording` is answered when the file is closed.
- A request for several cameras starts all or none. `DeviceState.recording` sums up all recordings, for clients that know only one.
- `WAITING` is sent as `PHASE_ON` with `waiting_for_camera`. The file is closed at once, and a new one starts when the camera is back. A camera that stops but was not unplugged ends in `FAILED`.

**Tunnel** (`tunnel/TunnelFsm`, one per selected device)

```
CLOSED -> OPENING -> OPEN
OPENING, OPEN -> RETRYING -> OPENING                 device or server lost; 1 to 5 s
OPENING, OPEN -> FAILED                              retrying cannot help (unsupported, or replaced)
RETRYING, FAILED -> OPENING                          the operator starts it again
any -> CLOSED                                        stop
```

- `start_tunnel` is answered when the tunnel is open or the first try failed, at the latest after 9 s (the server gives up after 10 s).
- One `TunnelAttempt` is one try, used once. The next attempt waits until the previous one has let go of the device.
- With the raw WebSocket a lost socket or a new network ends the attempt. `SwitchedConnection` instead opens its paths again while the attempt goes on, and ends it only after 15 s without any path (7.5 s for the first one with UDP only).
- Bytes are never dropped silently: if 256 KiB wait on either side, the attempt ends with an error that says data was lost.
- Two tunnels never open the same USB device. DTR is set only on devices with their own USB port (CDC ACM); on UART adapters it may be wired to a reset.

**Stale callbacks:** connection and tunnel attempts have a generation number, and each camera change is an attempt object. A callback of an older one is ignored. Keep this when adding asynchronous work.

**Remote shell** (`shell/`)
- `Settings.remoteShell` is off by default, asked at every open and every 500 ms while a shell is open.
- Output is read from the terminal only while the socket has little queued, and slowly while `LinkCongestionController` sees a queue on the link. So it waits in the shell and not in front of commands.
- Everything a shell starts has a mark in its environment. At the end all of it gets SIGHUP, then SIGKILL, also what left the session with `setsid`.
- It ends with the control connection, because then nobody could see or stop it.
- The native library is built for 4 KB memory pages. On a phone with 16 KB pages the shell may refuse to start, with an error; everything else works.

**Files, messages, calls, notifications and contacts** (`browse/`)
- Messages, calls, notifications and contacts are on with `personalData` in `app/build.gradle.kts`, which adds their permissions and the listener from `src/personalData/AndroidManifest.xml`. With `false` the app has only files: `Settings.isShared` is then always false for the rest, and their switches are left out.
- Read only. `Settings.Shared` has one switch for each, off by default, asked every 500 ms while a session or download is open. The Android permission is asked for only when the switch is on.
- A session ends with the control connection; downloads go on and end with the switch, the service or their own socket. An empty frame is sent only when nothing is missing: a failed download just loses its socket.
- `SharedFiles.resolve` is the only way from a path of the browser to a file. It checks the real path, after links, and leaves out this app's own folder.
- `DownloadThrottle` starts a download gently and quarters its speed on every tick with a slow link, so that it gives way before `LinkCongestionController` lowers the video.
- `NotificationHistory` keeps the last 2,000 in a plain file of the app, written at most every 30 s and deleted when the switch is turned off. A changed text is a new entry. Ids follow the clock and never come again, because the server has saved the old ones.
- `ChunkedListSender` with a `known_fingerprint` reads the whole list first and does not send it if nothing changed.
- `FrameCipher` encrypts a session with the key from the server. Without a key, from a server that is too old, `BrowseAccessReader.onlyFiles` turns the rest off: never send it unencrypted.
- `NotificationListener` is started by Android, also while the service is stopped. After an update Android 7 does not connect it again, so `checkSoon` asks for it 10 s after each start of the process.
- Messages come from providers that Android does not document (`content://mms-sms/`); a phone that refuses them gets a plain error.

## Threads

| Thread | Owns |
|---|---|
| main | UI, `UssoiService`, notification |
| `control` | `Session` and its state, `ConnectionFsm`, `RequestRouter`, `Tunnel*` decisions, telemetry |
| `ussoi-media` | `StreamService`, `ViewCameras`, `RecordingService`, `PeerSession`, video paths |
| `ussoi-camera` | everything in `CameraEngine` and `CameraScheduler`, for all cameras |
| `ussoi-encoder` | MediaCodec callbacks of `AvcEncoder` |
| `ussoi-recorder` | MediaRecorder and its files, one thread for each recording |
| `ussoi-picture` | textures and drawing of `PictureComposer` |
| `FrameRelay`'s GL thread | textures, `EncoderSink` |
| `<tunnel id>-read`, `-write`, `tunnel-close` | blocking serial I/O of one attempt, and letting go of its device |
| `<tunnel id>-link` | all state of one `SwitchedConnection`, and all calls to libwebrtc for it |
| `tunnel-release` | waits until stopped tunnels have let go of their devices, then answers or ends the shutdown |
| `shell`, `shell-write`, `shell-wait` | one remote shell: output and lifetime, input, waiting for its end |
| `browse`, `download` | one session: reading and sending. One download |
| `notifications` | `NotificationHistory` and its file |
| `device-info`, `log-writer` | slow reads for `get_device_info`, cells before Android 10; log files |
| OkHttp, libwebrtc | their callbacks, which only post to `control` or `ussoi-media` |

Rules:
- State belongs to one thread. Other threads post to it; do not add locks to share it.
- Never block `control`: no file, camera, serial or network I/O there.
- `MediaController` is called on `control` and calls back on `control`. `DefaultMediaController` is the only place that crosses to `ussoi-media`.
- Never call into libwebrtc from one of its callbacks; post first.
- `TunnelAttempt` listeners and `ServerSocket` listeners arrive on foreign threads. Serial bytes go straight from the socket thread to the attempt's queue, not through `control`.

## Video

- Both modes use the same `PeerSession`: the browser offers, the phone answers. ICE servers come encrypted in each `start_stream` and travel in `StreamFsm.Start`, because during a take-over there are two starts. They are for that stream only.
- `WEBRTC`: library encoder (`EncoderFactory` adds hardware H.264 before Android 10, where the library knows only Qualcomm and Samsung) and congestion control, optional audio, at most 60 fps, camera and rotation can change while live.
- `H264_UDP`: `AvcEncoder` -> `FrameSender` -> `H264Packetizer` on the browser's `video` data channel. No audio or rotation, and another camera only through a new view of a joined stream. `FrameSender.Channel.send` must not keep the packet, whose buffer is used again. When the channel fills up, `FrameSender` skips to the next keyframe: at most 150 ms of video may wait, plus one keyframe while it drains.
- **Direct or joined** (`StreamRules.isJoined`): a stream without a view, or above 60 fps, takes frames straight from one camera, as in 3.0.0. A stream with a view goes through `PictureComposer`, also with one camera. Several cameras are still one stream with one encoder; only cameras in the view run for it.
- Light and zoom belong to `CameraEngine`, not to an output: they stay when a recording joins, and `resetSettings` ends them when nothing uses the camera.
- A new view keeps the encoder, the picture size and the connection, in both modes. A camera's own size depends only on the picture size, so a new layout never disturbs a camera.
- A camera that records is never closed for a view, and stays connected to the picture when it leaves the view: changing the outputs of a running camera costs its file some frames. A start of a recording may close a camera of the view that cannot run beside it; that camera is back after the recording.
- A camera of the view that is missing or fails has a message in its tile. The others go on.
- `MultiCamera` in `DeviceHello` is missing on a phone with one camera and no USB; the phone then sends none of the new fields. Its limits come from the encoders, the cameras Android says may run together, and the USB cameras seen so far. When they change, `Session` sends `DeviceHello` again with the same key.
- Android wants all built-in cameras of a combination open before the first one is set up. So `CameraScheduler` closes one that streams for a moment when another joins it. One that records is never closed, so there the second camera is only tried; a phone may refuse it.
- A camera of the view that failed runs again when Android reports it free, but not within 1 s of a failed try, because that report comes from the try itself.
- When the phone is hot (Android 10 and later) the tiles get fewer pictures, the small ones first, and `reduced_by_phone` is set. Recordings are never changed.
- USB cameras are only those that Android itself lists (`LENS_FACING_EXTERNAL`). Many phones list none; nothing here reads a webcam over USB directly. Their frames are decoded by Android, so stream and recording each need an encoder, as with a built-in camera.
- Stream and recording may run together on one camera. The camera runs at the recording's rate, which must be at least the stream's; the stream drops frames through `FrameRelay`. High-speed sessions use one size for all outputs and give the stream at most 30 fps, so a faster stream is refused then.
- Cameras that record together share a folder in `videos`, see `RecordingFileName`. `StorageFolder` makes it once and remembers it, because searching a folder is slow on Android.
- Recordings continue in a new file before the 4 GB limit of MP4 on Android 8 and later. On Android 7 the recording stops there with an error.

## Errors and logs

- Failures reach the operator as a proto `Error` in plain language, either as the answer or, if nobody waits, inside `DeviceState` and as a `DeviceEvent`. Never answer `Ok` for work that did not happen.
- **Never log passwords, tokens, keys, sealed boxes, TURN credentials or SDP**, so never a whole `Envelope`, `Request`, `StartStream`, `OpenBrowseSession` or `IceServers`. The same goes for paths, messages, calls, notifications and contacts, and for the text of exceptions from reading them. Nor put them, or the text of an exception about them, into an `Error` or `DeviceEvent`: viewers see those.
- `AppLog` writes to `log/` in the chosen folder, or to app storage without one. Media code logs through `MediaLog`, which `UssoiApp` connects to `AppLog`.

## Android specifics

- The service starts only with the foreground types whose permission is granted. If Android refuses camera, microphone and location (a restart from the background), it runs with `connectedDevice` alone; the operator gets an event about it, and opening the app adds the rest through `UssoiService.refresh`.
- `Settings.wasRunning` is true from Start until Stop or a refusal by the server. With *Stay connected* on, the sticky restart, `ServiceRestartReceiver` (boot, app update, an alarm every 10 minutes) and opening the app all go on from there.
- From Android 11 a service restarted in the background gets no camera, sound or location. `WakeActivity`, an empty screen, opens for a moment to regain them. That needs *Display over other apps*; Android 7 to 10 need neither.
- After Android ends the process, the restart opens the tunnels that were open. Stream and recording are not resumed.
- An encoder never gets both camera and drawn frames: MediaTek ones keep the first pixel format and then show lines. `H264UdpPath` makes a new encoder when a recording joins.
- `Settings` resets itself if the keystore key no longer matches. The phone then has a new `deviceId` and empty fields. The key store also fails for a moment at times, mostly after a reboot: `Settings.get` then tries again for 2 s and throws `Unavailable` without deleting anything. Only the screens use `getOrReset`.
- Android keeps the `Runnable` of a finished thread as long as the `Thread` object. Do not let it hold an earlier attempt.
- Backup is off, so that a second phone cannot get the same `deviceId`. A new install gets a new one; the login also carries `ANDROID_ID`, only so that admins see that it is the same phone. From Android 8 it also changes with the key that signs the APK.
- Clear text traffic is allowed for `http://` servers on a LAN; the UI warns when the address is not a private one.
- `ServerDiscovery` runs only while the setup screen is visible. Android before 14 resolves one service at a time, so `ResolveQueue` asks in turn, and up to Android 13 a multicast lock is needed. Each run needs a new listener.
- A found server is only a hint, because anyone on the network can announce one. Choosing a row never connects.
- USB reads have no timeout on purpose: a timed read loses bytes on many devices. Closing the port ends the read.

## Tests

`app/src/test` runs on the JVM with stubbed Android classes (`isReturnDefaultValues`), so stubs return null or 0 and `org.json` does nothing there.

- State machines: connection, stream, recording. Also the sealed box, against the shared messages in `../proto`, backoff, kept signals, link guard, outbox, request router, network errors, resolve queue, server list, camera plan, order and limits of several cameras, rules and cameras of a view, picture layout, recordings of several cameras (`FakeCameras` is their phone), frame sender, packet layout, recording names, log rotation, byte queue, lost settings, switches, addresses, versions, power values.
- `TunnelTest`: a real `Tunnel` and WebSocket against `mockwebserver3` with a fake `SerialLink`, on timers ten times faster. It covers the tunnel state machine.
- `SwitchedConnectionTest`: a real WebSocket and a fake UDP path.
- `ShellManagerTest`: a real WebSocket against `mockwebserver3` with a fake `Terminal`.
- `EventRulesTest`: rules that are kept, when they fire, movement.
- `BrowseManagerTest`: sessions and downloads over real WebSockets with real files; the Android providers are a fake. `NotificationHistoryTest`, `DownloadThrottleTest`.

**Tested on a real phone** (TECNO IN3, Android 7.0, 2026-12-23): finding a server, login, both video modes at 1280x720, and recording while streaming. It delivered 16 to 17 of the requested 30 fps in a dark room; not yet measured in good light. Login and control went over `adb reverse`, video over Wi-Fi. *Stay connected* (2026-12-24): kill, update and Stop on the same phone and the emulator, reboot on the emulator only. Files, downloads, messages and contacts (2026-12-24): on the same phone and an emulator with Android 17, with control over `adb reverse`; SMS pages and live notifications on the emulator only.
 Tunnels over WebSocket, UDP and TURN, and changing between them while TURN was blocked (2026-12-25): on an emulator with Android 17 and a fake serial device.

Several cameras (2026-12-30): on an emulator with Android 17 only, whose two cameras were allowed to run together by a changed copy of the app. Both modes, new views, recording both, a camera taken away and given back in software, and forced heat. Later the same day with the unchanged app, on an emulator that declares both cameras as a combination: from Slide to Grid while live (WebRTC), recording both, and another app that takes the cameras. One camera at a time, with a changed copy: recording the camera in the picture.

Several cameras on the TECNO IN3 (2027-01-01), with a changed copy of the app whose USB cameras are drawn by the phone: Slide and Grid in both modes, up to 4 recordings at once, unplugging and replugging, and the folders of the recordings. The video dropped to 8 to 21 fps while 3 cameras recorded: WEBRTC was encoded as VP8 on the CPU, because the phone sends in the browser's first format. Since H.264 comes first and uses the hardware: 15 fps beside four recordings in 1080p, 20 in 480p, and 30 beside one of a real camera.

Events (2027-01-02): on an emulator with Android 17, every kind but *battery hot* and *enters an area*, SOS, and rules after a kill.

**Not tested on any device yet:** events, SOS sound and light on a real phone, any real USB camera, built-in cameras together on a real phone, high-speed sessions, long recordings and file switching, USB and Bluetooth links, SD cards of a real phone, folders with files over 4 GB, downloads during video or on a weak link, network changes, login over Wi-Fi, *Stay connected* after a reboot of a real phone, and the foreground service on newer Android versions. Unit tests say nothing about these. `LoginClient` and `Session` have no unit tests either.
