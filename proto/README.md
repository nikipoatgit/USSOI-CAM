# Wire contract, version 3

`ussoi/v1/ussoi.proto` defines every control message. This file covers what a schema cannot: sockets, login, packet layout and rules. **Change both in the same commit as the code.** `PROTOCOL_VERSION = 3`. There is no compatibility with 1.x and 2.x.

Generated code: `android/` and `server/` generate at build time. `web/` commits its output in `src/gen`; run `npm run proto` after a change.

## Sockets

| Path | Peer | Auth | Payload |
|---|---|---|---|
| `/ws/device/control` | phone | `Authorization: Bearer <deviceToken>` | binary frames, one `Envelope` each |
| `/ws/user?deviceId=` | browser | session cookie | binary frames, one `Envelope` each |
| `/ws/device/data?tunnelId=` | phone | Bearer | raw serial bytes |
| `/ws/data?token=&mode=` | external serial tool | tunnel token | raw serial bytes; `mode=control` may write, `mode=listen` only reads. Each user has their own token |

No video passes through the server. Query parameters may come in any order.

Close codes: `4401` token not valid, log in again. `4404` unknown device or tunnel. `4408` heartbeat lost. `4409` replaced by a newer connection. `4426` wrong protocol version. After `4401` a phone logs in again; after `4409` and `4426` nobody reconnects by themselves.

Heartbeat: phone sends WebSocket pings every 10 s. The server closes a phone socket silent for 25 s. Online means the control socket is open; it does not depend on telemetry. Telemetry is sent every 2 s; the phone skips a reading while older messages still wait for the network, so that a slow link carries the newest one.

## Weak links

Video goes another way than control, but both share the phone's radio. So video has to give way:

- The phone sends `LinkProbe` twice a second, never more than one at a time, and the server sends it straight back. The time this takes shows queues that the phone cannot see, such as those in the radio.
- When the time grows, the phone lowers the video bitrate in steps (60, 35, 20, 10 % of the wanted one) and then, only if the lowest one is still too much, pauses the video. It comes back in the same steps when the link is good again. `StreamState.link_limit_bps` and `link_paused` tell the operator.
- A data channel can stay nearly stopped after heavy loss. If live, unpaused H.264 video shows no picture for 5 s, the browser stops the stream and starts it again.
- While video is paused and the control connection is lost, it stays paused until the phone is connected again.

## Finding the server on a LAN

The server announces itself with mDNS / DNS-SD (Bonjour) as service type `_ussoi._tcp`, on every private IPv4 address it listens on. Nothing is announced when it listens on loopback only, when `http.port` redirects to HTTPS, or when `lan.announce=false`.

| Part | Content |
|---|---|
| Instance name | `lan.name`, by default the computer's name |
| Address and port | the server's private IPv4 address and its real HTTP port |
| TXT `protocol` | `PROTOCOL_VERSION`; the phone marks other versions as not compatible |
| TXT `version` | server version, for people |

The phone listens only while its setup screen is visible and builds `http://<address>:<port>` from the answer. The announcement is a convenience, not proof of identity: anyone on the network can send one. So the phone shows name and address, never connects or sends the room password until the user picks a server and presses Start, and the announcement carries no secret or room name.

## Phone login (HTTP, JSON)

`POST /api/device/authenticate`
1. `{type:"getKey"}` returns `{publicKey, challenge}`.
2. `{type:"login", deviceId, deviceName, appVersion, protocolVersion, data}` returns `{deviceToken, deviceId}`. `data` is base64 RSA-OAEP (SHA-256, MGF1 SHA-256) of `{roomId, roomPwd, challenge}`.

`deviceId` is a UUID the phone creates once and keeps, so a phone is the same device after every restart. Errors: `401 {error}` wrong room or password, or the phone belongs to another room (do not retry), `426 {error}` wrong protocol version (do not retry), `429` and `5xx` (retry with backoff and a new challenge). A used or expired challenge is a `503`.

## Request rules

- Every `Request` gets exactly one `Response` with the same `request_id`, sent only to the browser that asked. The server answers itself with `UNAUTHORIZED`, `DEVICE_OFFLINE`, or `TIMEOUT` after 10 s.
- `Ok` means the work is done, not only accepted. For `start_stream` it means the phone is in `WAITING_PEER`.
- State is never inferred from a response. Browsers draw `DeviceState`, which the phone sends as a full snapshot on every change. The server keeps the last `DeviceHello` and `DeviceState` and gives them to each new browser in `ServerHello`.
- Viewers may send only `get_info`. All other requests and all `Signal` messages need operator or admin.
- `request_id` appears in the logs of all three sides.

## Streaming, both modes

1. Browser sends `start_stream`. Phone goes `OFF -> STARTING -> WAITING_PEER` and answers `Ok`.
2. Browser sends `offer_sdp`; phone sends `answer_sdp`; both trickle ICE. Phone goes `LIVE` when connected.
3. The browser that started it owns the stream (`owner_peer_id`). Another operator gets `BUSY` until it stops; an admin may set `take_over`; the server clears that field for anyone else.
4. No connection within 15 s, or ICE `failed`, ends in `FAILED` with `NO_UDP_PATH`. There is **no fallback** through the server. `disconnected` gets 10 s to recover.
5. `PeerGone` from the owner stops the stream. Recording is never affected by stream or network events.

ICE servers come from the server's config in `ServerHello`, to both ends. The server may repeat `ServerHello` on an open socket to renew them; that does not disturb a running stream.

### `WEBRTC`
Offer has receive-only video and, if wanted, audio.

### `H264_UDP`
The browser creates one data channel, label `video`, `ordered:false, maxRetransmits:0`. The phone sends Annex-B access units split into packets of at most 1200 bytes. All fields are **big-endian**:

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | packet version, 1 |
| 1 | 1 | flags: bit 0 keyframe |
| 2 | 2 | packet index in frame, from 0 |
| 4 | 2 | packet count in frame |
| 6 | 4 | frame number, +1 per sent frame, wraps |
| 10 | 6 | capture time, epoch ms |
| 16 | rest | payload |

- Keyframes start with SPS and PPS. No B-frames.
- A frame missing any packet is dropped. After a loss the browser drops deltas until the next keyframe and sends the single byte `0x01` on the same channel to ask for one, repeating every 300 ms until it arrives. The phone honours at most one request per 250 ms.
- When `bufferedAmount` passes about 150 ms of the current bitrate, the phone skips frames up to the next keyframe and requests one from its encoder. It never queues old video, except that one keyframe may drain on top of that limit.
- Works only where the data channel finds a UDP path: LAN, public addresses, most NATs through STUN, or a TURN relay. Needs `VideoDecoder`, so HTTPS or localhost.

## Setups

| Setup | Control | Video |
|---|---|---|
| LAN | `http://ip` or HTTPS | direct |
| VPS | HTTPS on the server or a proxy in front | direct through STUN, or TURN on the VPS |
| Cloudflare tunnel | tunnel to the server's HTTP port | direct through STUN only; fails if UDP is blocked |
