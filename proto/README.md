# Wire contract, version 3

`ussoi/v1/ussoi.proto` defines every control message. This file covers what a schema cannot: sockets, login, packet layout and rules. **Change both in the same commit as the code.** There is no compatibility with 1.x and 2.x.

Names follow the [Buf style guide](https://buf.build/docs/best-practices/style-guide/). Units are part of a name (`_ms`, `_bps`, `_dbm`), a time is `..._at_ms` or `timestamp_ms`, a yes or no reads as one (`is_last`, `has_more`). HTTP paths name the thing first, then the action: `/api/rooms/create`.

Generated code: `android/` and `server/` generate at build time. `web/` commits its output in `src/gen`; run `npm run proto` after a change.

## Versions

`version.properties` is the only place for them. The app and the server read it when they are built; `web/package.json` repeats the release, and a test compares them.

| Number | Meaning | Changes |
|---|---|---|
| `release` `x.y.z` | Version of app, server and website, for people. Nothing is refused because of it | with every release: `z` for fixes, `y` for new features, `x` when `oldestProtocol` rises |
| `protocol` | The messages, sockets and login as described here | only when an older side could not work with the change |
| `oldestProtocol` | The oldest `protocol` the server still takes from an app | when the server drops support for older apps |
| Database schema | Number of entries in `Database.MIGRATIONS` | with every new table or column |

**Who works with whom.** The server decides. It takes apps from `oldestProtocol` to `protocol`, so **update the server first, then the phones**. An app speaks one version. The website comes from the server and always has the same. A patch or a new feature changes neither protocol number, so any app and server with the same numbers work together.

**What a difference looks like**

| Case | Result |
|---|---|
| App too old or too new for the server | `426` at login, `4426` on the control socket, with the side to update in the text. The phone shows it and tries again every minute and when its network changes, so it comes back by itself after the update |
| Page open while the server is updated | *Reload to update* appears on it. A part that cannot be loaded any more says so |
| Newer server, older database | Copied to `data/ussoi-schema-N.db`, then updated, all or nothing |
| Older server, newer database | Does not start, and says why |

**The handshake never changes**, because every old app has to understand the refusal: `POST /api/auth/public-key` and `/api/auth/device` with `protocolVersion` outside the encryption, status `426` with `{error}`, `protocol` in the address of the control sockets, close code `4426`, `Envelope.protocol_version`, and the TXT keys of the discovery.

**Changing the contract**

- Allowed without a new `protocol`: new messages, fields, enum values, commands, routes and optional JSON fields. The other side may be older, so it must work without them: unknown fields are ignored, an unknown command is answered with `UNSUPPORTED`, and an unknown enum value needs a sensible default.
- To let the website hide what an older phone cannot do, add a field to `DeviceHello`. It is empty for older apps. Never compare release numbers for this.
- Never reuse or renumber a field or enum value; mark removed ones `reserved`. The database and the phones store these messages, so this also holds for a new `protocol`.
- Everything else needs a new `protocol`. Then either the server keeps speaking the old one as well, or `oldestProtocol` rises too.
- `npm test` in `web/` compares the schema with `baseline.binpb` and fails when it is no longer compatible. After a release, and only then, `npm run proto:accept` makes the present schema the new baseline.

**Stored data** has names of its own that never change with the code: tables, setting keys, command names in the log, keys in the browser. A new meaning gets a new key. Reading must cope with what is missing or unknown. A file format without a version gets a new file name when it changes.

## Sockets

| Path | Peer | Auth | Payload |
|---|---|---|---|
| `/ws/device/control?protocol=` | phone | `Authorization: Bearer <deviceToken>` | binary frames, one `Envelope` each |
| `/ws/browser/control?deviceId=&protocol=` | browser | session cookie | binary frames, one `Envelope` each |
| `/ws/device/tunnel?tunnelId=` | phone | Bearer | raw serial bytes |
| `/ws/device/tunnel?tunnelId=&linkId=` | phone | Bearer | binary frames, one packet each, see "Serial tunnels" |
| `/ws/tunnel?token=&mode=` | external serial tool | tunnel token | raw serial bytes; `mode=control` may write, `mode=listen` only reads. Each user has their own token |
| `/ws/device/shell?shellId=` | phone | Bearer | binary frames, one `ShellMessage` each, at most 32 KB |
| `/ws/admin/shell?shellId=` | browser | session cookie of the admin login that opened the shell | the same |
| `/ws/device/browse?browseSessionId=` | phone | Bearer | binary frames, one `BrowseMessage` each, at most 256 KB |
| `/ws/admin/browse?browseSessionId=` | browser | session cookie of the admin login that opened it | the same, at most 32 KB from a browser |
| `/ws/device/download?downloadId=` | phone | Bearer | one `DownloadHeader`, then raw bytes, see "Files, messages, calls, notifications and contacts" |

No video passes through the server. Query parameters may come in any order.

Close codes: `4401` token not valid, log in again. `1000` a shell has ended, with the reason. `4404` unknown device, tunnel or shell. `4408` heartbeat lost. `4409` replaced by a newer connection. `1012` to a browser: connect again, its rights changed. `1013` to a phone or browser: its control socket could not keep up, connect again. `4426` wrong protocol version. After `4401` a phone logs in again; after `4409` nobody reconnects by itself. After `4426` a page does not either, and a phone tries again every minute.

Heartbeat: phone sends WebSocket pings every 10 s. The server closes a phone socket silent for 25 s. Online means the control socket is open; it does not depend on telemetry. Telemetry is sent every 2 s; the phone skips a reading while older messages still wait for the network, so that a slow link carries the newest one.

## Several cameras

Experimental. Only a phone that sends `DeviceHello.multi_camera` knows these fields. A page or phone without them works as before, with one camera.

- **View:** `CameraView` names the cameras of the picture, by place, and the layout. One camera fills the picture; several are joined on the phone into one picture. So there is always one stream, one encoder and one owner.
- **Limits change:** `multi_camera` counts the USB cameras seen so far. When one more is plugged in, the phone sends `DeviceHello` again on the same connection, with the same `ice_public_key`.
- **Not all cameras go together.** Built-in cameras can be open at the same time only within one set of `combinations`; without any, one at a time. A USB camera may be tried beside all others. A view or recording that does not fit is refused: `UNSUPPORTED` when its own cameras do not go together, `INVALID_STATE` when one does not go with a camera that records.
- The size of the picture is `StreamState.video` and does not change until the stream stops. `update_stream` with a `view` changes cameras and layout at once, in both modes and without a new negotiation. `video.camera_id` is the first camera of the view.
- The phone decides where each camera is and reports it in `StreamState.tiles`. Pages draw from it and never work it out themselves. A picture keeps its shape inside its tile, with black beside it.
- A view with an unknown or repeated camera, with none, or with more than `max_view_cameras` is refused with `INVALID_ARGUMENT`. A disconnected camera is allowed; its tile says so.
- High-speed sizes work only with one camera that offers them.
- **Recording** does not depend on the view or the stream. Each camera writes its own file, in the size of its `CameraRecording`, which stays until it stops. `start_recording` starts all its cameras or none: `UNSUPPORTED` when they are more than `max_recordings` with those that run, `INVALID_STATE` when one already records.
- `adjust_camera` switches the light or zooms a camera that is running, for the stream and its recording alike. Any operator may. A camera says what it can with `has_light` and `max_zoom`; older apps leave both empty. `DeviceState.camera_settings` lists the cameras that are not normal now. They become normal when nothing uses the camera any more.
- `DeviceState.recording` sums up `camera_recordings` for older pages: active while one is, with the video of the first and the earliest start.
- **Cameras come and go.** `DeviceState.camera_list` always has all cameras that were connected since the app started, with `disconnected` for those that are gone.
- A phone that is hot or too slow first slows down small tiles, then the large one, and recordings last. `reduced_by_phone` says so.

## Events

A phone that sends `DeviceHello.event_support` watches itself by rules and reports what happens. It keeps the rules in its own settings, so they stay the same in another room, on another server and after a long time offline.

- `DeviceState.event_rules` has all rules. Some come with the app (`built_in`): phone offline, battery low and battery hot are on, charger unplugged is off. Viewers see the rules; operators and admins change them.
- `save_event_rule` adds a rule or replaces the one with the same `rule_id`, so it can be sent again. `INVALID_ARGUMENT` when the id, threshold (1 to 100 for the battery, else 1 to 1,000), area (radius 20 m to 1,000 km, and 3 to 20 corners or none) or trigger is not valid, `INVALID_STATE` at more than 50 rules. `remove_event_rule` refuses a `built_in` one.
- An area is a circle, or a fence with `corners` if the phone says `area_corners`. The sides of a fence are straight lines, and it may have any shape. Its middle and radius are then the circle that holds it.
- When a rule fires, the phone sends a `DeviceEvent` with `trigger` set, and the time it happened. Like other events, the last 20 are kept while it is offline. A rule fires once and again only after its cause was gone: 3 percent, degrees or km/h back, 1 GB free again, inside the area again, a minute without movement. An inaccurate location does not count as outside.
- **`PHONE_OFFLINE` is noticed by the server**, 60 s after the connection is lost, if the last state of the phone has that rule switched on. The server then makes the `DeviceEvent` itself. It cannot have an alarm.
- The server keeps every event with a `trigger` and sends it to the browsers that asked for alerts (Web Push).
- `alert_sound` of a rule, repeated in its `DeviceEvent`, asks the browser to sound an alarm. It has nothing to do with SOS, which the phone itself gives.
- `set_alarm` starts or stops SOS on the phone, as sound, light or both. It ends by itself after 10 minutes, one of a rule after 1 minute. The sound uses the alarm volume at its loudest. The light needs a camera light that is not in use by a camera. `DeviceState.alarm` says what runs.

## Weak links

Video goes another way than control, but both share the phone's radio. So video has to give way:

- The phone sends `LinkProbe` twice a second, never more than one at a time, and the server sends it straight back. The time this takes shows queues that the phone cannot see, such as those in the radio.
- When the time grows, the phone lowers the video bitrate in steps (60, 35, 20, 10 % of the wanted one) and then, only if the lowest one is still too much, pauses the video. It comes back in the same steps when the link is good again, or when a pause shows that video was not the cause and the link itself is slower than before. `StreamState.link_bitrate_limit_bps` and `paused_by_link` tell the operator.
- A data channel can stay nearly stopped after heavy loss. If live, unpaused H.264 video shows no picture for 5 s, the browser stops the stream and starts it again. If the phone does not confirm the stop, the browser tries again later.
- While video is paused and the control connection is lost, it stays paused until the phone is connected again.

## Finding the server on a LAN

The server announces itself with mDNS / DNS-SD (Bonjour) as service type `_ussoi._tcp`, on every private IPv4 address it listens on. Nothing is announced when it listens on loopback only, when `http.port` redirects to HTTPS, or when `lan.announce=false`.

| Part | Content |
|---|---|
| Instance name | `lan.name`, by default the computer's name |
| Address and port | the server's private IPv4 address and its real HTTP port |
| TXT `protocol`, `oldestProtocol` | the versions the server takes; the phone marks a server that does not take its own as not compatible |
| TXT `version` | server version, for people |

The phone listens only while its setup screen is visible and builds `http://<address>:<port>` from the answer. The announcement is a convenience, not proof of identity: anyone on the network can send one. So the phone shows name and address, never connects or sends the room password until the user picks a server and presses Start, and the announcement carries no secret or room name.

## Encrypted passwords

A LAN server has no HTTPS, so every call that carries a password encrypts its body, from phones and browsers alike, also over HTTPS. The server refuses these calls unencrypted: `/api/auth/device`, `/api/auth/login`, `/api/admin/shell/open`, `/api/admin/browse/open`, `/api/rooms/create`, `/api/admin/users/create`, `/api/admin/users/set-password` and `/api/admin/turn-servers/create`.

1. `POST /api/auth/public-key` returns `{publicKey, challenge}`. A phone sends `{protocolVersion}` and may get a `426` here already. The key pair is new for each server process. A challenge works once, for 60 s.
2. The body of the real call is `{sealed}`: base64 of the X-Wing ciphertext (1120 bytes) followed by the AES-256-GCM output with its 16 byte tag. The message inside is the JSON of the call's fields and `challenge`.

- X-Wing joins X25519 and ML-KEM-768, so a recorded login stays closed also to a later quantum computer.
- Key (32 bytes) and nonce (12 bytes), in this order: HKDF-SHA256 of the X-Wing secret, no salt, info `USSOI sealed box v1`.
- Additional data: the API path as the server sees it, for example `/api/auth/login`.
- A message that cannot be opened, and a used or expired challenge, are a `503`: get a new key and try again.
- `sealed-box-test.properties` is one message that the tests of all three sides open. Its seed is no real key.

This protects passwords from anyone who listens. It does not replace HTTPS: someone who can change the traffic could swap the key or the web page, and on plain HTTP the session cookie and the device token stay readable.

## Encrypted TURN credentials

The server sends TURN credentials only for one stream, only to its browser and its phone, and always encrypted, also over HTTPS. It is the same box as for passwords in the other direction: the receiver makes the key pair.

| Receiver | Its public key (1216 bytes) | The box | Additional data |
|---|---|---|---|
| browser | `StartStream.ice_public_key`, a new pair for each `start_stream` | `Ok.sealed_ice_servers` | `ice for browser` |
| phone | `DeviceHello.ice_public_key`, a new pair for each control connection | `StartStream.sealed_ice_servers` | `ice for phone ` followed by the `request_id` that the phone sees |

- The box is raw bytes, not base64: X-Wing ciphertext (1120 bytes), then the AES-256-GCM output with its tag. Key, nonce and info are the same as above. Inside is an `IceServers` message. It may be empty, and then has 0 bytes.
- Every box has its own encapsulation. Private keys stay in memory and are forgotten with the stream request or the connection.
- The server takes `ice_public_key` out of `DeviceHello` before it stores or passes it on. In `StartStream` it removes whatever the browser put into `sealed_ice_servers`, and the phone gets neither `turn_selection` nor the browser's `ice_public_key`.
- A phone that cannot open its box answers with an error and does not start. A browser that cannot open its box stops the stream.
- `sealed-ice-test.properties` holds one box for each receiver, for the tests of all three sides.

The limits are those above. On plain HTTP somebody who copies the cookie or the device token and uses it can ask for credentials like its owner.

## Phone login (HTTP, JSON)

`POST /api/auth/device` with `{protocolVersion, sealed}` returns `{deviceToken, deviceId}`. Inside `sealed`: `{roomId, roomPassword, deviceId, deviceName, appVersion, androidId?, challenge}`. The version stays outside so that it can be checked first.

`deviceId` is a UUID the phone creates once and keeps, so a phone is the same device after every restart. A new install creates a new one. `androidId` is `Settings.Secure.ANDROID_ID`, which usually stays the same then and changes with a factory reset. It is only a hint that shows admins which entries are the same phone: it never identifies a phone or gives access, because anyone can send any. Errors: `401 {error}` wrong room or password, or the phone belongs to another room (do not retry), `426 {error}` wrong protocol version (retry every minute, see "Versions"), `429` and `5xx` (retry with backoff and a new challenge).

## Request rules

- Every `Request` gets exactly one `Response` with the same `request_id`, sent only to the browser that asked. The server answers itself with `FORBIDDEN`, `INVALID_ARGUMENT`, `NOT_FOUND`, `BUSY`, `DEVICE_OFFLINE`, or `TIMEOUT` after 10 s.
- `Ok` means the work is done, not only accepted. For `start_stream` it means the phone is in `WAITING_FOR_PEER`.
- State is never inferred from a response. Browsers draw `DeviceState`, which the phone sends as a full snapshot on every change. The server keeps the last `DeviceHello` and `DeviceState` and gives them to each new browser in `ServerHello`.
- Viewers may send only `get_device_info`. All other requests and all `Signal` messages need operator or admin.
- Only one `get_device_info` at a time goes to the phone, and its answer is for everyone who asked meanwhile. Each user may have 8 commands and 8 `get_device_info` waiting, and a phone 64 commands; more get `BUSY`.
- A browser's message may have 64 KB, a phone's 1 MB. A larger one closes the socket.
- `request_id` appears in the logs of all three sides.

## Streaming, both modes

1. Browser sends `start_stream` with its choice of TURN server. The server adds the phone's ICE servers. Phone goes `OFF -> STARTING -> WAITING_FOR_PEER` and answers `Ok`, to which the server adds the browser's ICE servers.
2. Browser sends `offer_sdp`; phone sends `answer_sdp`; both trickle ICE. Phone goes `LIVE` when connected.
3. The browser that started it owns the stream (`owner_peer_id`). Another operator gets `BUSY` until it stops; an admin may set `take_over`; the server clears that field for anyone else.
4. No connection within 15 s, or ICE `failed`, ends in `FAILED` with `NO_UDP_PATH`. There is **no fallback** through the server. `disconnected` gets 10 s to recover.
5. `PeerDisconnected` from the owner stops the stream. Recording is never affected by stream or network events.
6. An AI agent cannot take video itself. The server sends `show_video` to a page that the admin of its MCP link has open, and the page sends `start_stream` or `stop_stream` as for its user. It is sent to no page of another user. An `update_stream` of an agent comes from the server with the `peer_id` of that page. A page that does not know `show_video` ignores it, and the agent is told that nothing started.

### ICE servers

Only admins add STUN and TURN servers, in the web UI or the config file. `ServerHello.turn_servers` gives operators and admins their ids and names, and the server repeats `ServerHello` to browsers when the list changes; that does not disturb a running stream. `start_stream` names the choice in `turn_selection`:

| Value | ICE servers of this stream |
|---|---|
| `auto` | STUN and every TURN server. STUN here is that of the config file and of added servers without TURN |
| `none` | STUN only, so the path is direct or there is none |
| `config` | STUN and the TURN server of the config file |
| a number | STUN and that added server, which can have STUN addresses too |
| `config,3,7` | Several of them, with commas between |

- A `turn:` address without `?transport=` is sent twice, for UDP and for TCP. WebRTC tries both and prefers UDP.
- TURN is a way out, not a detour: with every choice a direct path is used when there is one.
- An empty value or a missing or unusable `ice_public_key` is an `INVALID_ARGUMENT`. An id that does not exist, or no longer, is a `NOT_FOUND`, also when others in the list exist. The server never uses another choice instead. Ids are not used again.
- Browser and phone get the same list. A stream that starts again by itself sends a new `start_stream` with the same choice and gets new credentials.
- Credentials made from a shared secret last 12 h; the secret itself never leaves the server. A stream may run longer, but if its network changes after that, it may have to be started again. A fixed user name and password stay valid for everyone who once got them, so prefer a long random shared secret.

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

## Serial tunnels

A serial tool always talks to the server over a WebSocket. What can be chosen is the way between phone and server, `StartTunnel.transport`. The phone remembers it for each tunnel.

| Choice | Way |
|---|---|
| `AUTO` (default) | UDP and WebSocket are both open. The bytes take UDP, direct or through TURN, and change to the WebSocket while UDP is blocked |
| `WEBSOCKET` | One WebSocket with the raw bytes and nothing else |
| `UDP` | UDP without TURN. Without a direct path the tunnel fails and tries again |
| `UDP_TURN` | Through a TURN server, also where a direct path exists. The phone may reach the TURN server over TCP or TLS; from there on it is UDP |

`ServerHello.supports_udp_tunnels` says whether the server can do UDP. If not, `AUTO` uses the raw WebSocket. A phone whose `TunnelState.transport` is empty cannot choose.

**Link.** For everything but the raw WebSocket the phone makes a random `link_id` for each connection to the serial device. All paths with this id belong to one byte stream in each direction. The server forgets a link 20 s after its last path, or when the phone sends `link_closed`; a new id replaces the old link.

**UDP path.** It is a WebRTC data channel between phone and server, set up with `TunnelSignal` on the control socket:

1. The phone sends `request` with a new `path_number`.
2. The server answers with `offer`, or with `error`. The channel has the label `tunnel` and is reliable and ordered. `sealed_ice_servers` is a box as under "Encrypted TURN credentials", with the additional data `ice for tunnel <link_id> <path_number>`.
3. The phone sends `answer_sdp`; both trickle ICE. For `UDP_TURN` the phone uses relay candidates only.

**Packets**, the same on both paths. Numbers are big-endian. Other types are ignored.

| Byte 0 | Bytes 1 to 8 | Rest |
|---|---|---|
| 1 data | offset of the first byte in the stream | at most 8 KB |
| 2 acknowledgement | offset up to which everything was passed on | |
| 3 ping | any number | |
| 4 pong | the number of the ping | |
| 5 hello | random number of the sender, the same for the whole link | |

- Each side sends a hello and a ping first on every path, then a ping every 500 ms. A path works from its first pong or acknowledgement until it was silent for 2 s (UDP) or 6 s (WebSocket).
- Each side chooses the path for its own bytes: UDP if it works, but after a change to the WebSocket only when UDP has worked for 3 s.
- After a change the sender repeats everything from the last acknowledged offset on the new path. The receiver takes only bytes that continue the stream, and drops what it has already. So nothing is lost or doubled.
- Acknowledgements go back on the path the data came from. A side that cannot pass bytes on does not acknowledge them; when 256 KB wait, the other side has to stop.
- Another hello number from the same side means that it was restarted and the stream is lost. The phone then starts a new link.

## Remote shell

An admin can run commands on a phone whose user has turned on *Allow remote shell*. It is off by default. The shell has the rights of the app, not more.

1. The browser calls `/api/admin/shell/open` with `{deviceId, password}`, always sealed. The password is the admin's own and is asked for each shell, because on plain HTTP a copied cookie must not be enough.
2. The server sends `open_shell` with a new id to the phone. Only the server sends it; from a browser it gets `FORBIDDEN`.
3. The phone checks its setting, starts the shell, opens `/ws/device/shell`, and only then answers `Ok`. Otherwise it answers with the reason. The call returns `{shellId}`.
4. The browser opens `/ws/admin/shell`. Both sockets must be there within 20 s of the request.

- `data` is raw terminal input and output, in UTF-8. `size` goes to the phone, `exit` comes from it as its last message.
- An id works once, for one phone and one login. One shell at a time per phone: a new one ends the old with `4409`.
- The shell ends, with everything it started, when either socket closes, the login ends, the phone loses its control connection, or its user turns the setting off. It cannot be resumed.
- It has sockets of its own so that it never delays the control socket. The phone marks them as background traffic, sends at most 256 KB/s, and 8 KB/s while the link is slow. Output waits in the shell meanwhile.
- The server logs the lines typed, not the output. It sees keys only, so lines finished with Tab or taken from the history are marked as incomplete. **A password typed into the shell is logged too.**
- On plain HTTP the content can be read and changed on the way. Use HTTPS outside a trusted network.

## Files, messages, calls, notifications and contacts

The app and the website can be built with files only, as 3.0.0 was. In such an app the others are always `STATE_OFF`, and calls are unspecified in an app that is too old for them.

An admin can look at these on a phone and download files and folders. Nothing can be changed, sent or deleted. The user of the phone allows each of the five with its own switch in the app; all are off by default.

**Opening**

1. The browser calls `/api/admin/browse/open` with `{deviceId, password, key}`, always sealed, for the reason given under "Remote shell". `key` is explained under "Encrypted browsing". The password is asked once and holds until the page is closed. An id is also good for `/api/admin/browse/saved-data` as long as the login lasts.
2. The server sends `open_browse_session` with a new id to the phone. Only the server sends it; from a browser it gets `FORBIDDEN`, and so does `open_download`.
3. The phone refuses with `ANDROID_PERMISSION` if all five switches are off. Otherwise it opens `/ws/device/browse` and only then answers `Ok`. The call returns `{browseSessionId, unavailableReason}`. If the phone is offline or refused, `unavailableReason` says why, and the id is good only for what is saved.
4. The browser opens `/ws/admin/browse`. Both sockets must be there within 20 s of the request.

- The phone's first message is `access`, which it sends again whenever a switch or an Android permission changes. A request for something not `READY` gets an error `ANDROID_PERMISSION`.
- The phone answers requests one after the other. Long lists come in several responses, each with at most 200 entries, the last one marked `is_last`. A new `list_folder` ends an older one that is still running, whose last response then has no entries. At most 16 requests may wait; more get `BUSY`.
- An id works once, for one phone and one login. One at a time per phone: a new one ends the old with `4409`.
- It ends when either socket closes, the login ends, or the phone loses its control connection.
- The server logs who opened it, the first time each of the five is looked at, and every download with its path.

**What there is**

- Files: the shared storage and SD cards, never the app's own data. The phone checks the real path, after links, for lists and downloads.
- Messages: SMS. MMS and chat messages (RCS) are not included.
- Calls: the call log, without recordings. Android keeps only the newest, often 500; the server keeps all it has seen. The number is empty if the caller hides it.
- Notifications: those showing now and the last 2,000 since the switch was turned on, kept on the phone and deleted when it is turned off. After `list_notifications` new and changed ones follow by themselves. Those of this app, ongoing ones and group summaries are left out.
- Contacts: names, numbers and e-mail addresses.

**What is saved**

The server reads the answers of the phone on their way to the browser and saves them: folder lists, contacts and conversations as they were last, and every message, call and notification, also those later deleted on the phone. The phone sends nothing by itself while nobody looks. The browser shows what is saved first and then asks the phone for the rest:

- Folders, contacts, conversations: the request carries `known_fingerprint`, the fingerprint of the saved list. If it still fits, the phone answers `unchanged` without the list. Only a finished list has a fingerprint, and only such a list is saved.
- Messages: `sync_messages` gives up to 500 after the last saved one, oldest first; while `has_more` is set the browser asks again. If that message is no longer on the phone, later ones are found by date, because some phones use an id again. The server therefore keeps messages apart by id and time. Calls work the same way with `sync_calls`.
- Notifications: `list_notifications` gives those after the last saved id. `active_ids` names all that are still on the phone; the server marks the others as dismissed.

**Encrypted browsing**

Every frame on `/ws/device/browse` and `/ws/admin/browse` is encrypted, also over HTTPS, so that nobody on the network can read messages, calls, notifications, contacts or folder lists on plain HTTP. Each side has a key of its own (32 random bytes) for one session. The server decrypts and encrypts again, because it saves what it passes on.

| Side | Who makes the key | How it travels |
|---|---|---|
| browser | the browser | `key` in base64 inside the sealed `/api/admin/browse/open`, see "Encrypted passwords" |
| phone | the server | `OpenBrowseSession.sealed_key`: a box as under "Encrypted TURN credentials", with the additional data `browse for phone ` followed by the session id |

- A frame is the AES-256-GCM output with its 16 byte tag, and holds one `BrowseMessage`. There is no additional data.
- The nonce (12 bytes) is not sent: one byte for the direction (1 to the server, 2 from the server), three zero bytes, then the number of the frame in that direction, from 0, in 8 bytes, big-endian. So a frame that is changed, left out, repeated or sent back does not open, and then the socket is closed.
- `response` of `/api/admin/browse/saved-data` uses the key of the browser too: base64 of the nonce (3, then 11 random bytes), then the output with its tag.
- A phone that can do this sets `DeviceHello.encrypted_browse`. Apps without it, such as 3.0.0, get no key and send files unencrypted. An app that gets no key, because the server is older, offers files only: everything else is `STATE_OFF`.
- **Downloads are not encrypted** beyond HTTPS: the browser saves them itself. The paths of downloads and of saved folders are readable too.
- `browse-frames-test.properties` holds frames that the tests of all three sides make and open.

The limits are those under "Encrypted passwords": it protects from those who listen, not from someone who can change the page or swap the key of the server. The server itself can read everything.

**AI agents**

An agent with an MCP link that allows it uses the same sockets of the phone. The server is the other end, where an admin has a browser:

- Files: `open_browse_session`, and then only `list_folder`; `open_download` for the content. Nothing is saved. The server never asks for messages, calls, notifications or contacts.
- Shell: `open_shell`, one for each command. The command is logged, its output is not.
- Pictures: `open_picture`, only for an app with `DeviceHello.pictures`. The phone answers over `/ws/device/download` like a download. With `camera_id` it takes a picture, also beside a stream or a recording, but never closes a camera for it: `CAMERA_ERROR` if the camera does not go with those in use, `BUSY` while another picture is taken. With `path` it makes a picture file smaller. Only the server sends it; from a browser it gets `FORBIDDEN`.
- The password is not asked. An admin gives the right with the link, and the switches in the app count.

**Downloads**

1. The browser calls `/api/admin/browse/start-download` with `{browseSessionId, path}`. The server sends `open_download` to the phone.
2. The phone opens `/ws/device/download`, sends `DownloadHeader`, and answers `Ok`, or an error. The call returns `{downloadId}`.
3. The browser opens `GET /api/admin/browse/download-file?downloadId=` as an ordinary download, with the same login, within 20 s. The id works once.
4. After the head every frame is raw bytes, at most 64 KB. **An empty frame means complete.** If the socket closes before it, the download has failed: the server then breaks off the HTTP answer, so that the browser does not take half a file for a whole one.

- Downloads are not stored on the server. While the browser is slow, the server does not read from the phone, and the phone does not read the file.
- A folder comes as a ZIP file made while it is sent, without compression, so that the phone has little work. Files that could not be read are named in `not-included.txt` inside it.
- At most 3 downloads at a time per phone; more get `BUSY`. A download goes on when the page is closed or the control connection is lost. It ends with the login, when the switch for files is turned off, or when the phone is removed or stopped.
- A download has a socket of its own, marked as background traffic, and becomes slower while the link is slow.

On plain HTTP all of this can be read on the way. Use HTTPS outside a trusted network.
