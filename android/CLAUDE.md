# android/ (USSOI phone app)

Android app (100% Java, XML views, single `:app` module) that turns a phone into a UAV camera and telemetry node. A foreground service logs in to a ground station, keeps a JSON control WebSocket open, and streams camera video, telemetry and USB/Bluetooth serial data.

- **Scope:** this folder only. Repo-wide rules are in `../CLAUDE.md`. The messages shared with the server are in `../proto/README.md`: read it before touching anything sent over the network.
- **Basis:** read from source (Dec 2026), not tested on a device. "(inferred)" means it depends on Android, OkHttp, Netty or libwebrtc behaviour that was not tested.
- **Source is the truth.** Most prose docs in this folder are stale, see "Stale docs".

Java paths below are relative to `app/src/main/java/com/github/nikipo/ussoi/`.

## Build

Run from `android/`, and open `android/` (not the repo root) in Android Studio.

```bash
./gradlew assembleDebug      # debug APK
./gradlew installDebug       # install on a connected device
./gradlew assembleRelease    # unsigned: no signingConfig
./gradlew lint
```

- min / target / compile SDK: 24 / 36 / 36. AGP 8.13.2, Kotlin plugin 2.0.21, Gradle wrapper 8.13, Java 11 source level. AGP needs JDK 17+ to run (inferred).
- `local.properties` with `sdk.dir` is required and gitignored. SDK platform 36 must be installed; platform 37 alone does not work.
- **There are no tests and no CI.** `app/src` contains only `main`, so verify changes on a device.
- Minify is off and `proguard-rules.pro` is the template. Turning on R8 will need keep rules.
- The version is in two places that must match: `versionName` in `app/build.gradle.kts` and `SaveInputFields.USSOI_version`, the one the user sees, which `VersionChecker` compares with the latest GitHub release of `USSOI-CAM`. The server now shares that repo, so a server release marked "latest" would look like an app update.

Dependencies in use: okhttp 5.1.0, usb-serial-for-android 3.9.0, Android-Bluetooth-Library 1.0.4 (`com.psp`), stream-webrtc-android 1.3.9 (`org.webrtc`), security-crypto, material, lifecycle-service, media3-common (only for `@UnstableApi`).
Declared but never imported: RootEncoder, CameraX, gson, Compose. Before removing `activity-compose`, note that `EdgeToEdge` and the activity-result APIs come from `androidx.activity`; keep an explicit dependency on it.

## Directory map

| Path | Contents |
|---|---|
| `ui/` | `MainActivity` (only activity), `UssoiStrings` (**wire vocabulary, not UI text**), `controller/ServiceController` (start/stop service) |
| `service/` | `ServiceManager` (foreground service), `AuthLogin` (HTTP login), `control/ConnectionManager` (control socket, telemetry thread) |
| `service/control/MessageRouter/` | `Router` (dispatch on `cmd`, reply envelopes), `StreamRoute` (media commands), `TunnelRoute` (serial tunnels), `StreamMode` |
| `media/` | `Media` interface, plus one implementation per mode |
| `media/h264/` | `H264Media`, `H264Config`, `CameraController` (Camera2, also used by WebRTC) |
| `media/hfh264/` | `HFH264Media`, `HFH264Config`, `HFCameraController`, `TextureviewHelper`; `GlRenderer` is unused |
| `media/webrtc/` | `WebRtcMedia`, `WebRtcPeerConnection`, `SurfaceCapturer`, `webrtcConfig` |
| `media/enocders/` (sic) | `StreamingEncoder` (MediaCodec AVC), `LocalRecorder` (MediaRecorder MP4) |
| `media/utility/` | `CameraHelper`, `HFCameraHelper`, `Resolution`, `SurfaceMode` |
| `network/Webscoket/` (sic) | `WebSocketHandler`, used for every socket |
| `network/update/` | `VersionChecker` |
| `tunnel/` | `Tunnel` interface, `usb/UsbHandler`, `bt/BluetoothHandler` |
| `hardware/` | UI-side selection: `usb/UsbDriverController`, `UsbSetupDialog`, `UsbDeviceMonitor`, `UsbAttachReceiver`, `bluetooth/BluetoothController` |
| `system/telemetry/` | `SysTelemetry` facade, `TelemetryPacketBuilder`, `PowerStatsProvider`, `SignalStrengthProvider`, `NetworkStatsProvider`, `LocationProvider` |
| `system/` (other) | `deviceInfo/DeviceInfoDynamic` (`get_info`), `deviceInfo/DeviceInfoStatic` (`get_identity`), `permissions/PermissionControl`, `power/PowerController`, `notification/ServiceNotificationHelper` |
| `storage/` | `SaveInputFields` (encrypted prefs, endpoint paths), `StorageController` (SAF folder), `StorageUtils` (URL cleanup), `logs/Logging` |

Dead code: `GlRenderer`, `CameraControl`, `msgPackerManager`, `WebrtcDataChannel`, `TunnelRoute.initUsbTunnels`, the `UsbAttachReceiver` rebroadcast, `BluetoothHandler.ACTION_BT_FAILED`, `KEY_turn_list`, `WebRtcMedia.setIceServers`, `WebRtcPeerConnection.createOffer`.

## Architecture

```mermaid
flowchart LR
  MA[MainActivity] -->|start and stop| SM[ServiceManager]
  SM --> AL[AuthLogin]
  AL -->|HTTP POST| GS[(Ground station)]
  SM --> CM[ConnectionManager singleton]
  CM --> WSC[WebSocketHandler control]
  WSC <-->|JSON text| GS
  CM --> ST[SysTelemetry]
  CM --> R[Router]
  R --> SR[StreamRoute]
  R --> TR[TunnelRoute]
  SR --> H[H264Media]
  SR --> F[HFH264Media]
  SR --> W[WebRtcMedia]
  H -->|binary| WSS[WebSocketHandler stream]
  F -->|binary| WSS
  WSS --> GS
  W <-->|WebRTC media, peer to peer| B[Browser]
  TR --> U[UsbHandler]
  TR --> BT[BluetoothHandler]
  U --> WSD[WebSocketHandler data]
  BT --> WSD
  WSD <-->|raw bytes| GS
  MA -.->|static TextureView| F
```

```mermaid
classDiagram
  class ServiceManager
  class ConnectionManager {
    +getInstance(ctx, url)
    +connect()
    +send(JSONObject)
    +close()
  }
  class WebSocketHandler {
    +setupConnection(path, token)
    +connSendPayload(JSONObject)
    +sendBytes(bytes)
    +getPendingBytes()
    +close()
  }
  class Router {
    +route(JSONObject)
    +getTunnelAndStreamStatus()
    +stop()
  }
  class Media {
    <<interface>>
    +init(Context)
    +StartStream()
    +StartRecording()
    +close()
  }
  class Tunnel {
    <<interface>>
    +init()
    +close()
    +isTunnelRunning()
    +getTunnelName()
  }
  ServiceManager --> ConnectionManager
  ConnectionManager --> WebSocketHandler
  ConnectionManager --> Router
  Router --> StreamRoute
  Router --> TunnelRoute
  StreamRoute --> Media
  TunnelRoute --> Tunnel
  Media <|.. H264Media
  Media <|.. HFH264Media
  Media <|.. WebRtcMedia
  Tunnel <|.. UsbHandler
  Tunnel <|.. BluetoothHandler
```

```mermaid
sequenceDiagram
  participant U as User
  participant SM as ServiceManager
  participant AL as AuthLogin
  participant GS as Ground station
  participant CM as ConnectionManager
  participant R as Router
  U->>SM: Start Service, after USB or BT dialog
  SM->>SM: wakelock, startForeground
  SM->>AL: login
  AL->>GS: POST getKey
  GS-->>AL: publicKey, deviceId, challenge
  AL->>GS: POST login with RSA-OAEP data
  GS-->>AL: deviceToken
  AL-->>SM: onSuccess on OkHttp thread
  SM->>CM: getInstance and connect
  CM->>GS: WS control with Bearer token
  loop every 5 s
    CM->>GS: telem
  end
  GS->>CM: command JSON
  CM->>R: route on main thread
  R->>GS: response or error
```

## Lifecycle rules

- **Startup gate:** `MainActivity.onResume` requires a SAF folder (`StorageController`) and creates `log/` and `videos/` in it. Recording fails if `videos/` is missing.
- **`ServiceManager`** is started, `START_STICKY` and not bindable. It holds a partial wakelock with no timeout until `onDestroy`.
- **Every login gets a new `deviceId`** from the server; the stored one is never sent back. Each service restart is therefore a new device, with a new server-side `DeviceSession` and empty caches.
- **`ConnectionManager` is a process singleton that is never reset.** `Router`, `TunnelRoute` (tunnel list built in its constructor), `is_params_set` and an old `Logging` reference survive a service stop/start in the same process.
- **`UsbHandler`, `SysTelemetry` and `SaveInputFields`** are also singletons. USB driver/name/baud and `SaveInputFields.selectedBtDevices` exist only in memory, so a sticky restart after process death has no usable tunnel.
- **Mode change:** `set_params` is refused while streaming or recording. Otherwise it closes the old `Media` and builds a new `StreamRoute`, whose constructor calls `Media.init()`.
- **Teardown:** stop telemetry thread, close control socket, stop telemetry providers, `Router.stop()` (tunnels, then media), close logging, release wakelock.

### Reconnect (`WebSocketHandler`)

- Reconnects only from `onFailure`: 1 s for attempts 1-10, then 3 s growing by 1 s per attempt up to attempt 60, then 60 s. Unlimited. The counter resets on open and the same token is always reused.
- Pings are disabled, the read timeout is 0 and `onClosing` is not overridden. A Close frame from the server is noticed only when a later write fails (inferred; matches OkHttp 4.12 source).
- Sends while disconnected are dropped silently. `getPendingBytes()` is the only back-pressure signal, and only video uses it.
- The server accepts the upgrade first and checks the token afterwards. A bad token or missing session appears as open followed by a Close frame, **not as HTTP 401** (Netty handler order, inferred).

## Threading rules

| Thread | Work |
|---|---|
| Main | UI, **every WebSocket callback**, `Router.route`, media start/stop including codec and SAF work, USB writes, HFH264 `getBitmap` |
| OkHttp | login callbacks, first `ConnectionManager` / `Router` construction, socket I/O |
| `ClientInfoSender` | builds and sends telemetry every 5 s, reads route state without locks |
| `H264-Drain` | encoder output, packet build, send |
| `CameraThread` / `HighSpeedCamThread` | Camera2 callbacks, one thread per start |
| `StreamSnapshotPoller` | HFH264 timing, JPEG compression, send |
| `UsbReadLoop` | USB to WebSocket |
| libwebrtc signalling thread | SDP, ICE and connection callbacks |
| Logging executor | one SAF open/write/close per log line |

When editing:
- Do not add blocking work to a command handler: it stalls the UI and all other commands.
- Do not hold the `WebRtcMedia` or `WebRtcPeerConnection` monitor across native calls; libwebrtc callbacks take the same monitors.
- Never join a camera thread from its own callback. `CameraController.stop()` guards this, `HFCameraController.close()` does not.
- A frame from `StreamingEncoder.dequeue()` aliases a reused buffer and is valid only until the next `dequeue()`. Join the drain thread before `close()`.

## Stream modes

| | `H264` | `HFH264` | `WEBRTC` |
|---|---|---|---|
| Payload | H.264 Annex-B over WS | **JPEG snapshots over WS, not H.264** | WebRTC peer to peer, with audio |
| Purpose | normal stream | high-fps local recording plus low-rate preview | low latency |
| Needed before `start_stream` | `set_stream_res` | **`set_record_res`** | `set_stream_res` |
| `set_stream_res.res` | size and fps | fps 1-15 only; size ignored; applies at next start | size and fps |
| `set_stream_res.bitrate` | encoder bits/s | JPEG quality = value / 8000, must be 1-100 | RTP max bits/s, min is half |
| `switch.camId` | index into camera list | camera ID | index into camera list |
| During `start_recording` | stream restarts | stream restarts | stays connected, capture switches to recording size |
| After `stop_recording` | stream stopped | camera closed but `IsStreaming()` stays true; `start_stream` and `set_params` are refused until `stop_stream` | stream continues |
| `stop_stream` while recording | error | **accepted**, recording loses video | error |
| `IsStreaming()` means | encoder started | `streamSurface != null` | peer connection CONNECTED |
| Needs `MainActivity` view | no | yes, static 1dp `TextureView` | no |

- Defaults: stream 400,000 bits/s and record 8,000,000 bits/s for H264/WebRTC. HFH264: record 16,000,000, quality 70, preview 10 fps. There is no default resolution.
- `StreamingEncoder`: AVC, surface input, 1 s keyframe interval, no profile/level/bitrate-mode set. SPS/PPS is prepended to keyframes.
- H264 and HFH264 drop frames when the socket queue exceeds a threshold: `(bitrate/8)*3` bytes for H264, fixed 150,000 for HFH264.
- **WebRTC: the browser offers, Android answers** with SEND_ONLY. One `PeerConnection` per device. STUN list hard-coded in `WebRtcMedia`, no TURN on the Android side.
- `rotate` works only in WebRTC and `flip` is empty everywhere, but both reply ok in H264/HFH264 as well.
- `LocalRecorder`: MP4, H.264 plus AAC 128 kbit/s 44.1 kHz mono, written to `videos/` with prefix `H264__`, `HFH264__` or `WEBRTC__`.

## Wire contract

See `../proto/README.md`. On this side the strings live in `UssoiStrings`, paths in `SaveInputFields`, login in `AuthLogin`, telemetry in `TelemetryPacketBuilder`, and video packets in `H264Media` and `HFH264Media`.

## Conventions and gotchas

- Add new keys and commands to `UssoiStrings`, then route them in `Router.route` **and** `StreamRoute.route`. Media commands need both.
- `Router.sendResponse(cm, cmdId, cmd, data)` and `sendError(cm, cmdId, cmd, error)` take two adjacent Strings that are easy to swap.
- Inside `Router`, `CMD_ID` is the key name `"cmdId"`; the request's value is the local `cmdId`.
- Failures in media calls are reported by throwing: `StreamRoute.route` turns the message into an error reply. `Tunnel.init()` does not throw on normal failures.
- `H264Media.surfaceMode` is sticky; only `init` and `StopRecording` reset it.
- `Logging.getIfInitialized()` can return null, and `closeLogging()` clears the singleton.
- Folder names `Webscoket` and `enocders`, and the lower-case class `webrtcConfig`, are misspelled or irregular in the code. Keep them unless renaming on purpose.
- Control messages are logged in full, including position and SDP, to the user-chosen folder. Do not add secrets to logs.
- `MainActivity` has no orientation lock, so rotation recreates it. The `UsbDriverController` constructor then clears the USB driver.

## Known issues (confirmed in code, not yet fixed)

**Connection and lifecycle**
- After a ground-station restart the app retries the old token forever. The server keeps tokens but not sessions, and nothing calls `AuthLogin` again.
- One failed login leaves the foreground service running with no retry.
- `WebSocketHandler.close()` does not cancel a scheduled reconnect, and a login that finishes after `onDestroy` still connects. After a stop during reconnect, the revived control socket still executes commands but sends no replies or telemetry.
- No ping, so a silently dead link can go unnoticed for minutes.
- A service restart in the same process keeps the old tunnel list, and in H264/WebRTC `start_stream` fails with "not initialized" until `set_params` is sent again. HFH264 stays initialized and reuses its unclosed socket with the old token.
- `startForeground` uses all manifest types. On Android 14+ a denied camera or location permission crashes the service (inferred).
- The microphone foreground type is not declared, so audio may be silent in the background (inferred).

**Tunnels**
- They cannot work against the current server: the tunnel list shape, the name field and the missing `?tunnelname=` query all disagree. `origin/tunnel-fix` (2 commits, unmerged, made before the move into `android/`) addresses all three; merge it with `git merge -X subtree=android origin/tunnel-fix`. It keeps the swapped arguments below, removes `status` from replies, and does not URL-encode the name.
- `TunnelRoute` swaps `cmd` and `cmdId` in successful replies. `get_params`, `get_res` and `get_tunnels` return the literal text `cmdId`.
- `start_tunnel` replies ok even when nothing started. `UsbHandler.isTunnelRunning()` always returns false.
- Serial writes run on the main thread with a timeout too short for large frames at low baud rates.
- Several Bluetooth tunnels share one global `SendReceive` listener.

**Media**
- `HFCameraController.close()` joins its own thread on camera disconnect/error, and the next stop then hangs the main thread.
- WebRTC monitors are held across native calls, which risks a deadlock with the signalling thread (blocking inferred).
- A failed `start_recording` in H264 leaves the stream stopped and unable to start until `stop_recording` or `set_params`.
- HFH264: see `stop_recording`, `stop_stream` and Activity dependency in the mode table. `close()` never closes its WebSocket, and quality set before streaming is lost.
- `WebRtcMedia.StartStream` before CONNECTED or after FAILED overwrites, and leaks, the previous peer connection.
- `WebRtcMedia.close()` while streaming starts a camera reconfigure thread that races the teardown. Exceptions there, and in Camera2 callbacks, are uncaught.
- `Router.setParams` stores the new mode before the busy check, and replies ok even when `Media.init` fails.
- Camera and recorder errors never reach the operator; telemetry keeps saying streaming or recording.
- H264 back-pressure drops arbitrary frames rather than skipping to the next keyframe.

**Telemetry and UI**
- `READ_PHONE_STATE` is never requested, so cellular signal and network types stay unknown on a normal install.
- Telemetry is sent every 5 s but the server marks a device offline after 3.5 s of silence.
- Old GPS fixes are repeated with no age. Battery current from the charge counter ignores elapsed time.
- Changing only the room ID or only the password in the UI is discarded.

## Stale docs

| File | Problem |
|---|---|
| `README.md` | endpoints, `sessionKey` flow and telemetry example are from the old protocol |
| `DOCUMENTATION.md` | names removed classes (`ClientInfoProvider`, `FrameStreamController`, `WebRtcHandler`, `MediaRecorderSink`), 58-byte telemetry, relative microsecond PTS, Android-side WebRTC offer, TURN prefs, 5-attempt reconnect |
| `ussoi-request-response-state.md` | wrong telemetry keys and interval, `resolution`/`Fps` keys, `stats`/`identity` commands, nested `tunnel_name` |
| `output/app.puml` | old class structure |
| Comments in `SysTelemetry`, `TelemetryPacketBuilder`, `DeviceInfoStatic` | mention 58 bytes / 116 characters, display and LTE data; the offset table in `TelemetryPacketBuilder` is correct |

## Planned: Protocol Buffers

Status and decisions are in `../CLAUDE.md`. Places to change on this side: `WebSocketHandler.connSendPayload`, `ConnectionManager.send`, `Router.route`, and the empty `onPayloadReceivedByte` in `ConnectionManager`. Likely library: `protobuf-javalite`.
