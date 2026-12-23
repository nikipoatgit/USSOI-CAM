# web/ (USSOI browser UI)

React 19 + Vite 7 + react-router-dom 7, plain JSX. Login, rooms, the device page (video, telemetry, commands) and admin.

- **Scope:** this folder only. Repo-wide rules are in `../CLAUDE.md`. Messages are in `../proto/README.md`, HTTP routes in `../server/CLAUDE.md`.
- Written from source (Dec 2026). Code wins over this file.

## Build
Run from `web/`: `npm ci`, then `npm run build`. Lint with `npm run lint`. There are no tests.

- **`dist/` is committed and is what the server serves**, from `../../web/dist` relative to `server/app`. No Gradle task builds it. After changing `src/`, rebuild and commit `dist/` too.
- `npm run dev` has no proxy in `vite.config.js`, so it cannot reach `/api` or `/ws` on the Java server.

## Directory map (`src/`)

| Path | Contents |
|---|---|
| `App.jsx` | Routes: `/login`, `/home`, `/Device/:DeviceId`, `/admin`; anything else goes to `/login` |
| `pages/Device/DevicePage.jsx` | Owns all device page state; children only display |
| `pages/Device/useWebSocket.js` | Socket wrapper, used for control and for stream |
| `pages/Device/useWebRTC.js`, `useH264Player.js`, `useJpegPlayer.js` | The three video paths |
| `pages/Device/parseTelemetry.js` | Telemetry decoder |
| `pages/Admin/` | Users, Devices, Ws are live; Logs and Backup are placeholders |
| `shared/theme.js`, `shared/ui.jsx` | The theme and helpers in use |

## Video and state
- The player is chosen from the last known stream mode, because the video header has no codec field: `H264` uses WebCodecs, `HFH264` shows JPEGs, `WEBRTC` is peer to peer.
- UI mode `mse` means a canvas player (WebCodecs or JPEG); MediaSource is not used.
- Displayed latency is browser clock minus phone clock, so it includes any clock difference.
- The browser always makes the WebRTC offer.

## Known issues (confirmed in code, not yet fixed)
- `VideoDecoder` needs a secure context, so H264 mode shows nothing on plain HTTP except on localhost. The JPEG path is not affected.
- After a WebCodecs error, `useH264Player` never creates a new decoder. Video stays frozen until ON is pressed again or the page is reloaded.
- The page asks for params, cameras and identity only once per socket open. If the phone is offline then, a reload is needed.
- The UI shows a new stream mode before the phone accepts it, and ignores a rejection.
- Telemetry byte 12 is decoded with a transport table, so LTE shows as "13". A missing GPS fix is shown as 0,0.
- The bitrate field is labelled "kbps" but holds KB/s (multiplied by 8, then 1000).
- Viewer pages request `get_identity`, are refused, and the error goes to everyone on the device.
- In HFH264 mode the phone accepts stream fps 1-15; the panel also offers 20 and native camera rates.
- Home "Online" shows the total device count.
- Log rows for sent commands have no title (`message.typ` typo in `useWebSocket.js`). Admin CSS loads last and overrides same-named Home page classes (`.sidebar`, `.top-bar`, `.modal`, `.toast`, `.form-grid`, `.device-card`, `.btn-primary`).

## Conventions and gotchas
- The connect effects in `DevicePage` depend on the callbacks passed to `useWebSocket`. Keep those callbacks memoized, or the socket reconnects on every render.
- `sendCmd` does not queue. A command sent while the socket is closed is lost.
- The UI does not know the user's role and shows every button to everyone.
- The `ui_state`, `ack` and `data` branches in the UI have no sender on the server, so `uiState` stays null. Status dots come from telemetry.
- Global CSS from all pages ships in one bundle. Prefix new class names per page.
- Dead code: `pages/Device/theme.js`, `pages/Device/ui.jsx`, `pages/Device/TunnelsOverlay.css`, `App.css`, and the `startTunnel`/`stopTunnel` props of `SettingsPanel`.
- Stale: `README.md` is the unmodified Vite template; the header of `useH264Player.js` says microseconds but the value is epoch milliseconds; labels in `ClientConfigOverlay.jsx` ("MSE", "RTSP / HLS", "High frame-rate H264") do not match the real transports.

## Planned: Protocol Buffers
Status and decisions are in `../CLAUDE.md`. Places to change on this side: `sendCmd` and `onmessage` in `useWebSocket.js`, `parseTelemetry.js`, and `handleMessage` in `DevicePage.jsx`.
