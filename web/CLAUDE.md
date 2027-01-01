# web/ (USSOI browser UI)

React 19, plain JSX, Vite 7, react-router 7, CSS modules, Leaflet. Login, home (rooms and phones), device page, admin.

- **Scope:** this folder only. Repo rules are in `../CLAUDE.md`. The contract is `../proto/README.md` and `../proto/ussoi/v1/ussoi.proto`; HTTP routes are in `../server/CLAUDE.md`.
- Code wins over this file.

## Commands
Run from `web/`: `npm ci` (again whenever `package-lock.json` changed), `npm run dev` (proxies `/api` and `/ws` to `localhost:8080`), `npm test` (vitest), `npm run lint`, `npm run build`, `npm run docs` (website of the code comments, in `docs/`; TypeDoc, because Doxygen cannot read modern JavaScript), `npm run proto` (regenerates `src/gen`, never edit it by hand), `npm run proto:accept` (only after a release, see "Versions" in `../proto/README.md`).

Load a part of a page later with `lazyPart` from `src/ui/lazyPart.js`, never with React's `lazy`: its file may be gone after an update of the server.

**`dist/` is committed and is what the server serves.** After changing `src/`, rebuild and commit `dist/` too.

## Map

| Path | Contents |
|---|---|
| `src/core/` | Everything without React, unit tested in `test/` |
| `src/core/ControlClient.js` | Control socket: greeting, requests matched by `request_id`, reconnect, close codes |
| `src/core/StreamSession.js` | This browser's own stream, both modes: its states, from `start_stream` to teardown |
| `src/core/MediaConnection.js` | The media path of one attempt: peer connection, ICE, tracks or data channel |
| `src/core/FrameAssembler.js` | H264_UDP packets to ordered frames, pure |
| `src/core/H264Player.js` | WebCodecs decoder and canvas; asks for keyframes |
| `src/core/DeviceModel.js` | Joins the above into one immutable snapshot for `useSyncExternalStore` |
| `src/core/sealedBox.js` | Encrypts calls that carry a password (`sealedApi` in `src/api.js`) and opens the ICE servers of a stream, in JavaScript because plain HTTP has no `crypto.subtle` |
| `src/core/release.js` | Notices that the server was updated while the page is open; `TopBar` then offers to reload |
| `src/core/controlReasons.js` | Why each control is disabled, as operator text |
| `src/core/notice.js` | Which event shows by itself above the controls |
| `src/core/streamStats.js` | Bitrate, frame rate and path of the running stream, from two readings |
| `src/core/telemetry.js` | Telemetry as rows; marks the few that are always in view |
| `src/core/turnAddress.js`, `iceJson.js` | STUN and TURN addresses as typed; the pasted JSON of a provider, checked and sorted by login |
| `src/core/adminLogs.js` | Logs of the admin pages: days, CSV files (fetched in batches), lines of a graph |
| `src/core/locationTrack.js` | The way of a phone from saved locations: rests, gaps, speeds and their colours, lines for the map, playing |
| `src/core/MessageSocket.js` | A socket beside the control socket, used once: open, send, one reason for its end |
| `src/core/ShellClient.js` | The browser end of a remote shell |
| `src/core/BrowseClient.js` | Files, messages, calls, notifications and contacts of a phone: requests matched by id, access, live notifications. It keeps no data |
| `src/core/FrameCipher.js` | Encrypts that socket and opens saved answers, with a key for each visit |
| `src/core/browseUtils.js` | Pure parts of that page: reading what the server saved, joining it with what is new, sorting, the way to a folder, menu keys, search, why something is off |
| `src/core/roomAccess.js` | Which rooms a user may enter: the admin's choice as request fields, and in words |
| `src/core/errors.js` | Plain-language errors, including why there is no UDP path |
| `src/core/videoSettings.js` | Valid camera, size and fps choices, saved per phone in localStorage |
| `src/core/cameraView.js` | Phones with several cameras: which are shown and how. The operator's choice, fitted to the phone, and each change of it (arrows, layout, ticks, swap) as pure functions |
| `src/core/ViewChanger.js` | Sends changes of the view one at a time and of fast ones only the newest; `wanted` until the phone reports it |
| `src/core/pictureGeometry.js` | Where the phone's tiles are on the page, with black bars and rotation |
| `src/core/cameraRecordings.js` | The recordings of several cameras as rows, summary and requests, and the default size |
| `src/pages/` | `LoginPage`, `HomePage`, `device/`, `admin/` |
| `src/pages/admin/` | Tabs Users (with the rooms each may enter; admins have all), Phones, Connections, Activity, MCP (links for AI agents), Settings (log telemetry, days to keep, TURN servers). `Logs.jsx` opens from a phone: `Readings` draws with `Graph.jsx`, `Map history` is `MapHistory.jsx` with `PathMap.jsx`, loaded only when opened. `useLocationTrack.js` loads the way in parts and then asks every 2 s for what is new, which is also how it is live. `Shell.jsx` asks for the password, then loads `Terminal.jsx` with xterm.js only when needed |
| `src/pages/admin/Notifications.jsx` | The bell of the admin page: a newer server, if there is one |
| `src/core/events.js` | What the rules of a phone watch for, in words, and new rules |
| `src/core/area.js` | Circles and fences of events: shapes, moving, and how far a place is outside. The app does the last in `AreaMath`; change both together |
| `src/core/alarmSound.js` | The beeps of an alert with sound |
| `src/core/push.js`, `public/sw.js` | Web Push in this browser; the service worker only shows alerts and caches nothing |
| `src/core/twoStep.js` | Secret and QR text of a two-step login, made in the browser |
| `src/pages/device/Events.jsx` | The events of a phone. They take the place of the video and its controls, which stay mounted but hidden, and its own stream is paused |
| `src/pages/admin/Activity.jsx`, `TwoStep.jsx` | Who did what; the form that switches two-step login on |
| `src/core/features.js` | `PERSONAL_DATA`: messages, calls, notifications and contacts, on. The app has the same switch |
| `src/pages/admin/data/` | "Data" of a phone. Without `PERSONAL_DATA` it is called "Files" and has no other tabs. `DeviceData.jsx` asks for the password, then loads `BrowseSession.jsx` with its tabs. `RowMenu` is the menu of a right click; the Download button of a row does the same, also where a long press opens no menu. Each tab shows what the server saved first (`savedData.js`, `useBrowseList.js`), then what the phone has new; without the phone, or with its switch off, only what is saved |
| `src/pages/device/Panel.jsx` | The side panel and its tabs: Settings, Recording (only with several cameras), Map, Tunnels (with the path of the bytes to the server, only if phone and server can choose, and for admins the TCP and UDP port for programs), Network (TURN servers of the stream), Details, Log. All have the same width, only Map is wider. Events comes first and opens in place of the video |
| `src/pages/device/useVideoChoices.js` | The operator's settings fitted to the phone; camera, view and bitrate apply at once while live. `several` is null for a phone or mode with one camera, and then nothing of the next two rows is drawn |
| `src/pages/device/CameraOverlay.jsx`, `CameraTiles.jsx`, `ViewControls.jsx` | Over the picture: arrows and name, or the tiles that change places by dragging or selecting. Below it: Slide, Grid and the Layout menu |
| `src/pages/device/Recordings.jsx`, `recordings.js`, `RecordingControls.jsx` | The Recording tab, what it shares with the main page, and Record and Stop below the video |
| `src/ui/` | Shared Button, Field, Check, State, ErrorText, TopBar with the account menu; `ApiForm`, the add, password and rooms forms: posts named inputs and `fixed`, sealed unless `send` says otherwise |
| `src/ui/map.js` | The Leaflet map with its tiles, for the device page and the map history |
| `src/hooks.js`, `src/RequireUser.jsx` | API polling while the tab is in view, removing after a question, signed-in user, role guard |

## State machines
Both use `StateMachine.js`: a transition table, illegal events ignored and logged, each change logged as `component: OLD -> NEW (reason) rid=...`.

- **Link** `STOPPED, CONNECTING, READY, WAITING_RETRY, ENDED`. READY means `ServerHello` arrived; a later one brings a changed list of TURN servers to choose from (ids and names) and leaves a stream alone. A request without an answer for 12 s means the link is dead (the server always answers within 10 s), so it reconnects. After 15 s without any message it sends `get_device_info` as a test, because the browser reports no error for a path that died silently. `ENDED` follows 4401, 4404, 4409 and 4426: no automatic reconnect.
- **Session** `IDLE, REQUESTING, NEGOTIATING, LIVE, RECOVERING, STOPPING, FAILED`.
  - All resources of one try live in an `attempt`, closed by `#release()`. Its `MediaConnection` calls nobody after `close()`; code that awaited something must check `#current(attempt)`.
  - Each try makes a new key pair, sends the public key and the operator's TURN choice with `start_stream`, and opens the ICE servers in the `Ok`. An automatic restart keeps the choice and gets new credentials. A removed server is never replaced by another choice; the server's error says so.
  - Stop waits for a pending `start_stream` before sending `stop_stream`.
  - An automatic restart keeps what was changed live: camera, view and bitrate go into the new `start_stream`, and mute, pause and rotation follow as an `update_stream` as soon as the phone is live.
  - If only the control link drops, the picture stays as long as the phone sends. When the link is back and the phone reports `OFF`, the same stream is started again.
  - The phone's state counts only while it is online. Before that the server sends the last one it knows, which may be old.
  - Lost media goes to `RECOVERING`. For 10 s it may come back by itself. Then, or as soon as the phone reports that it lost the path, the browser stops the old stream and starts it again, for up to 5 minutes, also when the phone was offline meanwhile. It does not after Stop, when somebody else took the stream, for an error that a new network cannot cure, or for a first start that failed.

## Look
The owner's rules are in `../CLAUDE.md`, "Look and feel". How they are kept here:
- **Device page:** the video is the page. Top line with the connection, then video, notices, controls and key values; all of it stays in view without scrolling. Everything else is in the side panel, closed by default, below the controls when narrow.
- `global.css` has all colours. Only `State`, `.good`, `.warn`, `.bad` and `ErrorText` use green, amber and red, always with a word. The one exception is the speed on the map history (`SPEEDS` in `locationTrack.js`), with its legend and the speed in numbers. The one main button of a page is `kind="primary"`; rarely used actions are `kind="plain"`.
- No boxes: `.list` rows and `.group` parts are separated by a thin line. Add forms open on demand.
- Text says why the main action is not possible (on the video, next to Start). Other disabled controls have a `reason` on hover, and controls that do not apply are left out.
- Errors and warnings show above the controls until dismissed or tried again. State errors stay as long as the state.
- Full screen covers the whole page, so that Stop, the recording and the connection stay in view.
- Check a change at 390, 768 and 1400 px.

## Rules
- A room is known by its `roomKey`. `roomId` is only what people type on the phone, so show it but never use it to tell rooms apart.
- A phone without `DeviceHello.multi_camera` (3.0.0) opens one camera for stream and recording, so both use the same choice; it cannot change while recording. A recording has the stream's size unless the operator sets its own. For these phones nothing on the page may change.
- With `multi_camera`, except at a high frame rate: the view and the recordings do not depend on each other. Size, rate and bitrate of the settings mean the whole picture and offer the sizes of all cameras, because the picture keeps its size when the cameras change. Take the cameras from `camerasOf`, which knows those that were plugged in later, and ask `togetherRule` which of them can run together. A phone that runs one at a time has the arrows but no Slide, Grid and Layout, and its Record button records the camera in the picture.
- Tiles, names and layout are drawn from `StreamState.view` and `tiles`, never from the click. What was asked for shows only as "Changing". Change the view through `choices.several.change`, so that fast clicks add up and send only the newest. While the phone is offline but its picture goes on, names are those it reported last, and no tiles are drawn, because nothing can be changed.
- With several cameras no button of the page may lie on a tile, because it would take its taps, so Full screen is below the video. The line about the stream and the text for changing places share `.top` of `CameraOverlay`, so that they never cover each other.
- A camera is *Unplugged* everywhere the operator reads it; *Disconnected* is only the connection of the page. The fields in the contract stay `disconnected`.
- At a high frame rate the phone streams or records, not both: `Controls` stops one before it starts the other, and a `Hint` says so on hover.
- Draw from `DeviceState`, never from what was clicked. Disabled buttons carry a `reason`.
- Plain HTTP on a LAN is supported: do not use `crypto.randomUUID`, `navigator.clipboard` or other secure-context APIs. Only H264_UDP may need HTTPS, and it says so.
- H264_UDP decoding runs on the main thread. A frame is lost when a packet more than 2 frames newer arrives; the decoder skips to a keyframe when it is more than 8 frames behind.
- Styles are CSS modules. `global.css` holds only tokens and bare elements.
- No third-party hosts except map tiles (Esri, OpenStreetMap), and a map loads only when its tab is opened and there is a location.
- Data of a phone: paths come from the phone, never build one from names. Long lists go through `LongList`. A download is an ordinary link to the server, so no file is held in the page.
- Never log what a phone's data page or map history shows, SDP, ICE servers, their keys and boxes, or tunnel tokens.
- Map history: a position counts as a move only beyond what its accuracy explains, because a phone at rest reports positions around it. A rest of a minute or more is one point with two times. After 2 minutes without a location the line is dashed and the speed unknown. The phone's own speed goes before the one from distance and time. Its times are the server's, never this computer's clock.
- 64-bit proto fields are `bigint`; convert before arithmetic.
