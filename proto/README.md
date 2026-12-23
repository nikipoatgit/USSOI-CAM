# Wire contract

The one description of what the phone, server and browser send each other. **Change this file in the same commit as the code.** `.proto` files will live in this folder too; none exist yet, and everything below is today's JSON and hand-packed binary.

| Side | Where the strings and layouts live |
|---|---|
| Phone | `android/.../ui/UssoiStrings`, `storage/SaveInputFields` (paths), `system/telemetry/TelemetryPacketBuilder` |
| Server | `server/.../ussoi/UssoiStrings`, `WebApp/DevicePage/UserCommandRouter` (roles) |
| Browser | `web/src/pages/Device/DevicePage.jsx`, `useWebSocket.js`, `parseTelemetry.js` |

**Adding a command:** phone `UssoiStrings`, `Router.route`, and `StreamRoute.route` for media; server `UssoiStrings` and a role list in `UserCommandRouter`; browser `handleMessage` in `DevicePage.jsx`; then the table below.

## Phone login
`POST /api/device/authenticate`, two steps:
1. `{type:"getKey"}` returns `{publicKey, deviceId, challenge, expiresAt}`.
2. `{type:"login", deviceName, deviceId, data}` returns `{deviceToken, deviceId}`.

- Login `data` is base64 RSA-OAEP (SHA-256, MGF1 with SHA-256) of `{roomId,roomPwd,challenge,timestamp}`. The timestamp may differ from server time by 30 s at most. The RSA key pair is new for each server process. `expiresAt` is not enforced.
- Every login gets a new `deviceId`. Browser and admin HTTP routes are in `server/CLAUDE.md`.

## WebSocket paths
| Path | Peer | Auth | Payload |
|---|---|---|---|
| `/ws/device/control` | phone | `Authorization: Bearer` | JSON text |
| `/ws/device/stream` | phone | Bearer | binary video, phone to server |
| `/ws/device/data?tunnelname=` | phone | Bearer, and the tunnel must be known | raw serial, both ways |
| `/ws/user?deviceId=` | browser | session cookie | JSON text |
| `/ws/user/stream?deviceId=` | browser | session cookie | binary video, server to browser |
| `/ws/data?tunneltoken=&tunnelname=&deviceid=&mode=` | serial tool | tunnel token only | raw serial; `mode=control` can write, any other value only listens, a missing `mode` is refused |

- The first query parameter shown must come first; routes use `startsWith`. Note `deviceId` on user routes and `deviceid` on `/ws/data`.
- Binary frames on the two control sockets are ignored at both ends. Tunnel payloads have no framing.

## Control messages
```
browser to device   {cmd, cmdId, param?}         WebRTC messages also carry type:"request"
device success      {type:"response", cmd, cmdId, status:"ok", data?}
device/server error {type:"error", cmd, cmdId, error}
telemetry           {type:"telem", cmd:"telem", hex}
WebRTC from device  {type:"response", cmd, cmdId:0, data}
```

- **Every device message and server error goes to all browsers on that device.** The UI does not match replies by `cmdId`.
- `cmdId` is not reliable from the app: `get_params`, `get_res` and `get_tunnels` replies contain the literal text `cmdId`, and successful tunnel replies have `cmd` and `cmdId` swapped.

## Commands
| Command | `param` | Reply `data` | Role |
|---|---|---|---|
| `get_params` | | `{HFSupport,Stream_mode,params_set}`; `Stream_mode` is `WebRtc`/`H264`/`HFH264`/`None`, so compare case-insensitively | any |
| `get_res` | | `{cameras:[{cameraId,normal:[{width,height,fpsRanges:[{min,max}]}],high_speed:[...]}]}` | any |
| `get_tunnels` | | server and UI expect `{name: running}`; the app sends `{tunnels:[names]}` | any |
| `get_identity` | | `{Device,CPU,Sim}` | admin, operator |
| `get_info` | | keys `"1"` GB array `[ramTotal, ramFree, internalTotal, internalFree, then total/free per SD card]`, `"2"` serving cells, `"3"` neighbour cells; -1 = unavailable | admin, operator |
| `set_params` | `{Stream_mode:"WEBRTC"/"H264"/"HFH264"/"NONE"}` | none, followed by an extra `get_params` reply | admin, operator |
| `start_stream`, `stop_stream`, `start_recording`, `stop_recording` | | | admin, operator |
| `start_tunnel`, `stop_tunnel` | `{name}`; the app reads top-level `tunnel_name` | | admin, operator |
| `set_stream_res`, `set_record_res` | `{res:{width,height,fps}}` or `{bitrate}` in bits/s; send separately, `res` wins | | admin, operator |
| `switch` | `{camId}` number | | admin, operator |
| `play`, `pause`, `flip`, `rotate` | | | any |
| `mute` | `{state}`, true = muted; WebRTC only | | any |
| `webrtc_sdp` | `{sdp:{type,sdp}}` | same shape | any |
| `webrtc_ice` | `{candidate:{candidate,sdpMid,sdpMLineIndex}}` | same shape | any |

- The phone answers "Params not set" to stream, recording, camera and WebRTC commands until a `set_params` succeeds. `stop_stream` and `stop_recording` are exempt.
- The browser always makes the WebRTC offer. The phone has one peer connection. A WebRTC offer sent while no stream is running is dropped without a reply.

## Telemetry layout
`hex` is 93 characters: 46 **little-endian** bytes as hex, plus one status character. Decoder: `parseTelemetry.js`.

| Offset | Type | Field |
|---|---|---|
| 0 | i16 | battery current, mA, negative = discharging |
| 2 | u8 | battery level, % |
| 3 | f32 | battery temperature, C (the UI labels it "Thermal") |
| 7 | u8 | thermal status 0-6, 0xFF unsupported (not decoded by the UI) |
| 8 | i16 | cellular signal, dBm, -127 unknown |
| 10 | i16 | Wi-Fi signal, dBm, -127 unknown (decoded, not shown) |
| 12 | u8 | Android `TelephonyManager.getNetworkType()`, 0xFF unknown |
| 13 | u8 | Android data network type, 0xFF unknown |
| 14, 18 | i32 | upload, download of the app only, KB/s x 100 |
| 22 | i32 | session data, MB x 100 |
| 26, 30 | f32 | latitude, longitude; 0,0 means no fix |
| 34, 38, 42 | f32 | accuracy m, speed m/s, altitude m |
| char 92 | hex digit | bit 0 tunnel, bit 1 streaming, bit 2 recording |

## Video frame layout
Same bytes on `/ws/device/stream` and `/ws/user/stream`.

| Bytes | Meaning |
|---|---|
| 0 | 1 = keyframe, 0 = delta; always 1 for JPEG |
| 1-8 | phone clock, epoch **milliseconds**, u64 **big-endian** |
| 9.. | mode H264: Annex-B H.264, SPS/PPS in front of keyframes. Mode HFH264: one JPEG |

- The header has no codec field. The browser picks its decoder from the last known stream mode.
- Displayed latency is browser clock minus phone clock, so it includes any clock difference. In H264 mode the phone stamps the packet after encoding.
- A failed telemetry build sends all zeros, which looks like valid data. There is no version, timestamp or checksum.
- **Byte order differs:** telemetry is little-endian, the video timestamp is big-endian.
- What `res`, `bitrate` and `camId` mean depends on the stream mode; see the mode table in `android/CLAUDE.md`.

## Known disagreements (not yet fixed)
| Topic | Phone | Server and browser |
|---|---|---|
| `get_tunnels` reply | `{tunnels:[name]}` | `{name: running}` |
| `start_tunnel` / `stop_tunnel` name | top-level `tunnel_name` | `param.name` |
| Tunnel socket | no query | needs `?tunnelname=` |
| Successful tunnel reply | `cmd` and `cmdId` swapped | |
| Online status | telemetry every 5 s | offline after 3.5 s |
| Network type byte | `TelephonyManager` value | browser decodes it as a transport type |
| Missing GPS fix | sends 0,0 | shown as a real position |
