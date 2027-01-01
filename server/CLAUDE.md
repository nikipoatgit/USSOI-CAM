# server/ (USSOI ground station)

Java 21, Netty 4.2, SQLite, protobuf. Accepts phones and browsers, checks who may do what, relays control messages and raw serial bytes, and serves `../web/dist`. No video passes through it.

- **Scope:** this folder only. Repo rules are in `../CLAUDE.md`. The contract is `../proto/README.md` and `../proto/ussoi/v1/ussoi.proto`: sockets, close codes and request rules are described there, not here.
- Setup for users (LAN, VPS, Cloudflare) is in `documentation/`.
- Code wins over this file.

## Commands
Run from `server/`, and open `server/` (not the repo root) in IntelliJ.

| Task | Command |
|---|---|
| Run | `./gradlew run`, optionally `--args="--config=path"` |
| Test | `./gradlew test` |
| Install | `./gradlew installDist`, then `build/install/ussoi/bin/ussoi` |
| Website of the code comments | `doxygen`, then open `build/docs/html/index.html` |
| Installer | `./gradlew installer` makes the `.deb`, `.exe` or `.dmg` of this system in `build/installer`, with Java and `../web/dist` inside. Windows needs WiX 3. Test an installed one with `packaging/smoke-test.sh <program>` |
| Release | Follow `documentation/release.md`. A tag `server-x.y.z` makes `.github/workflows/installers.yml` build and test all installers and put them in a draft release. Do not publish a `.deb` built on a new Linux: it does not run on older ones |

Java classes of the messages are generated from `../proto` at build time. For the UI with hot reload, run this server on port 8080 and `npm run dev` in `../web`.

## Map
Java root: `src/main/java/ussoi/`

| Path | Contents |
|---|---|
| `Main`, `Server` | Start and stop. `Server` builds every object and passes it by constructor; there are no singletons |
| `Config` | `server.properties` plus `USSOI_*` variables. All problems are reported together; unknown keys are errors, and so is a `web.root` that would publish the database, TLS key or config file |
| `InstalledApp` | What differs when started from an installer: folder of settings and data, web UI, a Terminal window on macOS |
| `Version` | The versions from `../proto/version.properties`, and which apps the server takes |
| `UpdateChecker` | Asks GitHub for a newer `server-x.y.z` at the start and daily, on its own thread. Logs it once; admins see it in the web UI. A failure is only a DEBUG line |
| `http/HttpHandler` | Last handler of an HTTP connection: `/healthz`, redirect, origin check, then sockets, API or files |
| `http/Routes` | The `/api` table: session and role check, errors to JSON |
| `http/ConnectionLimit`, `http/RequestDeadline` | At most 2,000 connections, 100 from one address (loopback excepted), and 15 s for a request to arrive |
| `http/WebSocketUpgradeHandler` | Who may open which WebSocket |
| `http/ClientInfo` | Caller's address and whether it came over TLS, also behind a proxy |
| `http/StaticFiles` | The web UI, kept in memory until a file changes, text also as gzip for browsers that accept it. A path without a dot in its last part gets `index.html` |
| `http/DownloadResponse` | A download as an HTTP answer |
| `api/` | Handlers: `UserApi`, `AdminApi`, `SettingsApi`, `LogsApi`, `ShellApi`, `BrowseApi`, `SavedDataApi`, `DeviceLoginApi`. `SealedRequests` opens the encrypted ones first. `PasswordCheck` asks an admin for the password again, with one limit of attempts for all its users |
| `auth/` | Roles, PBKDF2 passwords, tokens, `SealedBox` (decrypts passwords, encrypts ICE servers), challenges, rate limits |
| `alerts/` | `AlertService` keeps what the rules of a phone noticed and sends it with `WebPush` (RFC 8291 and 8292, threads `push-`) |
| `mcp/` | AI agents: `McpEndpoint` speaks the protocol, `PhoneTools` has the tools, `Skills` the guides from `src/main/resources/skills/`. `PhoneAccess` gets pictures, files and the shell over `PhoneSockets`, where the server itself is the other end. Add a tool there, and to `documentation/mcp.md`; change the skills that should use it |
| `ws/SocketHandler` | Base of all sockets: ping, silence limit, close |
| `ws/ControlSocket` | Frames to `Envelope`. The protocol version is checked before, in `WebSocketUpgradeHandler` |
| `ws/LoginSocketRegistry` | Closes browser sockets when their login ends |
| `device/DeviceSession` | One phone and its browsers: requests, pushes, signalling, stream owner |
| `device/DeviceRegistry`, `CommandFormatter` | The live sessions; what a command asked for, in words for the log |
| `device/DeviceLink`, `PendingRequests`, `IceServerProvider` | Online state machine, unanswered requests, the STUN and TURN servers of one stream with 12 h credentials |
| `tunnel/` | Serial relay with its state machine and backpressure. The phone's side is one raw WebSocket or a `PhoneLink`, whose `SwitchedStream` changes between UDP and WebSocket. `WebRtcUdpConnector` is the only class that knows libdatachannel. `ToolPorts` opens the plain TCP and UDP ports for programs, `TcpTool` and `UdpTool` handle them |
| `relay/` | `Relay` joins a socket of a phone to one of an admin, with backpressure; `RelayRegistry` keeps those of one kind, one per phone, ids used once; `RelaySocket` is an end of one, or of a download |
| `shell/` | Remote shells: `Shell` (a relay), `ShellLineParser` (lines for the command log) |
| `browse/` | Files, messages, calls, notifications and contacts, encrypted with `auth/FrameCipher`: `BrowseSession` (a relay that saves what the phone answers), `BrowseGrantRegistry` (who gave the password), `Download` (from the socket of the phone to the HTTP answer), `DownloadRegistry` |
| `lan/` | Announces the server with mDNS. `LanAddresses` picks the addresses, `LanAnnouncer` follows changes of the network, `MdnsAnnouncement` is the only class that knows JmDNS |
| `db/` | `Database` (thread, migrations), `UserStore`, `DeviceStore` (rooms, phones, tunnels), `SettingsStore`, `EventLog`, `TelemetryLog`, `SavedDataStore` (what admins have seen of a phone) |

## HTTP
Every API call but `/api/admin/browse/download-file` is `POST` with a JSON body and answers JSON. Errors are `{error}` with text for people: 400 bad input, 401 not logged in, 403 role or foreign origin, 404, 405, 409 already exists, 426 wrong app version, 429 too many attempts, 500, 503 busy.

Paths marked * take their fields only encrypted, as `{sealed}`, see `../proto/README.md`.

| Path | Role | Body | Answer |
|---|---|---|---|
| `/api/auth/public-key` | open | | `{publicKey, challenge}` |
| `/api/auth/login` * | open | `userId, password, code?` | `{ok, role, name}` and the login cookie, or `{needsCode: true}` when the user has two-step login and there is no `code` |
| `/api/auth/logout` | viewer | | `{ok}` |
| `/api/auth/me` | viewer | | `{userId, name, role}` |
| `/api/rooms/list` | viewer | | Only rooms the user may enter: `[{roomKey, roomId, roomName, devices: [{deviceId, name, online, lastSeenAt, replacedByDeviceId?}]}]`. `replacedByDeviceId`, for admins only, is the newest entry of the same phone after the app was installed again |
| `/api/rooms/create` * | admin | `roomId, roomName, password` | `{ok}`. ID and name must be new. |
| `/api/rooms/delete` | admin | `roomKey` | `{ok}`, removes its devices too |
| `/api/tunnels/list` | operator | `deviceId` | `[{tunnelId, name, token, phoneConnected, controllers, listeners, portOpenTo, port, portError}]`. The token is the caller's own. `port` is 0 if there never was one |
| `/api/tunnels/set-port` | admin | `deviceId, tunnelId, openTo` (`off`, `server`, `network`) | `{portOpenTo, port}`. The server chooses the number |
| `/api/auth/device` * | open | see `../proto/README.md` | |
| `/api/admin/users/list` | admin | | `[{userId, name, role, createdAt, allRooms, roomKeys, twoStep}]` |
| `/api/admin/users/create` * | admin | `userId, name, password, role, allRooms, roomKeys` | `{ok}`. The rooms must be given, except for admins, who always have all |
| `/api/admin/users/set-rooms` | admin | `userId, allRooms, roomKeys` | `{ok}`. Counts at once: the user's pages connect again (close code 1012) and open serial tools end |
| `/api/admin/users/delete` | admin | `userId` | `{ok}`. The last admin cannot be removed. Also ends their tunnel tokens and open serial tools |
| `/api/admin/users/set-password` * | admin | `userId, password` | `{ok}`, ends that user's other logins, tunnel tokens and open serial tools |
| `/api/admin/devices/delete` | admin | `deviceId` | `{ok}` |
| `/api/admin/settings/get` | admin | | `{telemetryEnabled, retentionDays, turnServers: [{id, name, urls, sharedSecret}]}`. Never a TURN user name or password. The server of the config file comes first, with `id` null |
| `/api/admin/settings/update-logging` | admin | `telemetryEnabled, retentionDays` | `{ok}`. 1 to 365 days; older logs are deleted at once |
| `/api/admin/turn-servers/create` * | admin | `servers: [{name, urls, username, password}]` | `{ok}`, all or none; at most 5 in the end, each with its own name and 1 to 10 STUN or TURN addresses, which share the login and are kept in one column, one per line. With STUN addresses only there is no login. With an empty `username`, `password` is a coturn shared secret |
| `/api/admin/turn-servers/delete` | admin | `id` | `{ok}`. A stream that uses it goes on, the next start is refused |
| `/api/admin/telemetry/samples` | admin | `deviceId, from, to` | `[{timestamp, batteryPercent, ...}]`, at most 300 readings spread over the time |
| `/api/admin/telemetry/list` | admin | `deviceId, from, to` | The same, every reading, oldest first, at most 5,000. For more, ask again from the last `timestamp` + 1 |
| `/api/admin/telemetry/locations` | admin | `deviceId, from, to` | `{locations: [[timestamp, fixAt, latitude, longitude, accuracyM, speedMps]], nextFrom, hasMore, serverTime}`, oldest first, from at most 20,000 readings. Repeated fixes and steps under 3 m within 30 s are left out; unknown accuracy and speed are null. Ask again from `nextFrom` while there is `hasMore`, or later for what is new |
| `/api/alerts/list` | viewer | `deviceId, beforeId?` | `[{id, timestamp, message}]`: what the rules of the phone noticed, newest first, at most 100 |
| `/api/alerts/push-key` | viewer | | `{publicKey}` for a Web Push subscription |
| `/api/alerts/subscribe` | viewer | `endpoint, publicKey, auth` | `{ok}`. This browser gets the alerts of all phones the user may see. Only known push services |
| `/api/alerts/unsubscribe` | viewer | `endpoint` | `{ok}` |
| `/api/admin/two-step/enable` * | admin | `password, secret, code` | `{ok}`, for the caller. Ends their other logins |
| `/api/admin/two-step/disable` * | admin | `userId, password` (of the caller) | `{ok}` |
| `/api/admin/activity/list` | admin | `userId?, beforeId?` | `[{id, timestamp, userId, component, message, detail, deviceName, result}]`: what users did, newest first, at most 100 |
| `/api/admin/mcp/list` | admin | | `{shared, links: [{deviceId, name, token, userId, enabled, canControl, canTakePictures, canReadFiles, canUseShell, lastUsedAt}]}`. The link is `/mcp/<token>`. `shared` is the one for several phones, with `deviceIds`, or null |
| `/api/admin/mcp/create` | admin | `deviceId, canControl, canTakePictures?, canReadFiles?, canUseShell?` | `{ok}`. One link for each phone. What is missing is not allowed, also in the paths below |
| `/api/admin/mcp/update` | admin | `deviceId, enabled, canControl` | `{ok}` |
| `/api/admin/mcp/delete` | admin | `deviceId` | `{ok}` |
| `/api/admin/mcp/create-shared` | admin | `deviceIds, canControl` | `{ok}`. There is at most one |
| `/api/admin/mcp/update-shared` | admin | `deviceIds, enabled, canControl` | `{ok}` |
| `/api/admin/mcp/delete-shared` | admin | | `{ok}` |
| `/api/admin/commands/list` | admin | `deviceId, from, to, beforeId?` | `[{id, timestamp, userId, command, detail, result}]`, newest first, at most 1,000. `result` is `ok`, the error, or null without an answer |
| `/api/admin/shell/open` * | admin | `deviceId, password` | `{shellId}` once the phone is ready, else 409 with the reason. See `../proto/README.md`, "Remote shell" |
| `/api/admin/browse/open` * | admin | `deviceId, password, key` | `{browseSessionId, unavailableReason}`. `unavailableReason` is why the phone did not open it, else null. See `../proto/README.md`, "Files, messages, calls, notifications and contacts" |
| `/api/admin/browse/start-download` | admin | `browseSessionId, path` | `{downloadId}` once the phone sends, else 409 with the reason. Only for the login that opened the browsing |
| `/api/admin/browse/saved-data` | admin | `browseSessionId, type, path?, conversationId?, beforeTimestamp?, beforeId?` | What is saved, for the login that opened the browsing: `{response, savedAt, hasMore}`, with `lastId, lastTimestamp` for conversations, calls and notifications. `type` is `folder`, `contacts`, `conversations`, `messages`, `calls` or `notifications`; `response` is an encrypted `BrowseResponse` in base64; messages, calls and notifications come 100 at a time, newest first |
| `/api/admin/browse/delete-saved-data` | admin | `browseSessionId` | `{ok}`. Deletes all that is saved of this phone and ends the browsing |
| `GET /api/admin/browse/download-file?downloadId=` | admin | | The file, or a ZIP of the folder. Once, for the same login. A failure in the middle closes the connection |
| `/api/admin/connections/list` | admin | | `[{deviceId, name, roomName, online, browsers: [{peerId, userId, role}]}]` |
| `/api/admin/updates/get` | admin | | `{version, newerVersion}`, the second null if none is known |

- `GET /mcp/<token>` tells a person how to add the link to an agent. `POST /mcp/<token>` is not part of `/api`: JSON-RPC of the Model Context Protocol (versions 2025-03-26 to 2025-11-25), without a cookie. The token is the login. Newer clients fall back to `initialize` after the plain 400 they get. What an agent does is logged as the user `AI agent of <admin>`.
- One request at a time on a connection: the next one before the answer closes it. A body may have 20 KB. Without these limits a client that never reads or never finishes could use up the memory.
- Login attempts are limited per IPv4 address or IPv6 /64, and five times as many per /48.
- Roles in JSON are lower case. Each role includes the ones before it: viewer, operator, admin.
- `GET /healthz` answers `{ok, version}` without a login and is never redirected.
- The login cookie lasts 7 days, `HttpOnly`, `SameSite=Strict`. It is `session` over HTTP, and `__Host-session` with `Secure` over HTTPS: with one name, an HTTPS login would block later HTTP logins on the same host. The database holds only hashes of session and phone tokens.
- `trustProxy` is `false`, `cloudflare` (address from `CF-Connecting-IP`) or `forwarded` (last entry of `X-Forwarded-For`). Both read `X-Forwarded-Proto`, and only from a connection that comes from this machine. The other header is ignored, because a visitor can send it.

## Sockets
- `WebSocketUpgradeHandler` finishes its checks **before** answering the handshake. A refused client still gets the handshake and then the close code, because browsers cannot read an HTTP status there. Only an unknown path gets a 404.
- After opening, it asks again whether the login is still valid, since it may have ended in between.
- A push to all browsers is encoded once (`DeviceSession.broadcast`) and its bytes are shared, so nobody may change them.
- A control socket that cannot keep up is closed with 1013. A dropped message would leave a wrong picture, and a new connection starts with a full snapshot.
- Tunnel sockets send a pong every 4 s without being asked. The peer's own pings can wait unread behind serial data or while its socket is paused, and OkHttp on the phone gives up after 10 s without a pong.
- `ServerHello` gives operators and admins the ids and names of the TURN servers, never an address. It is sent to browsers again when an admin changes them. Viewers get none, because they get no video.
- TURN credentials leave the server only for a `start_stream`, encrypted once for the browser and once for the phone. `DeviceSession` looks the choice up, seals the same list twice on its event loop (about 2 ms each), and keeps the browser's box until the phone answers `Ok`. The phone's key comes with its `DeviceHello` and is neither stored nor passed on.
- A download is never stored: `Download` reads the phone only while the browser takes the bytes. The rule that closes an HTTP connection after 60 s of silence does not count while it waits for the phone, whose own socket is watched.
- What the server itself asks of a phone (`open_shell`, `open_browse_session`, `open_download`, `open_picture`) goes through `DeviceSession.sendRequest`. Browsers may not send these.
- Close through `SocketHandler.close(...)`, never `channel.close()`: it waits up to 3 s so that the peer sees the code.
- Phones get the request id as `original~n`, because two browsers may use the same one. The logs show the original, so one id can be followed on all three sides.
- A stream whose owner is gone (server restart, or the phone was offline when the owner left) is ended by sending the phone `PeerDisconnected` when it reports its state.

## Threading
- **Never block a Netty event loop.** Anything slow returns a `CompletableFuture`.
- Each `DeviceSession`, `Tunnel`, `Relay` and `Download` belongs to one event loop. Their public methods only hand over to it with `loop.execute`, so their fields need no locks. Do not touch the fields from a callback of the database.
- Peers live on other loops. `Peer.send`, `Peer.close` and `SocketHandler.close` may be called from any thread.
- One thread `db` runs all SQL (`Database.call`). Two `crypto-` threads do PBKDF2 and decryption behind a queue of 64; when that is full the caller gets 503. Two `files-` threads read web files.
- One thread `ports` opens and closes the TCP and UDP ports of tunnels, one after the other, because that blocks.
- One thread `udp` creates and closes the UDP paths of tunnels. Sending happens on the loop of the tunnel; events of the native library come on its own threads and are handed to that loop.
- One thread `lan` does all mDNS work, because JmDNS blocks for seconds. The goodbye runs while the server stops and may delay the exit by 3 s at most.
- Payloads are reference counted: `Tunnel.received`, `Relay.toPhone`, `Relay.toBrowser` and `Download.Receiver.write` take over one reference.
- Stopping: sockets first, so the sessions can save their state, then the loops, the database last.

```mermaid
flowchart LR
  P["Phone"] <-->|"Envelope"| D["DeviceSession"]
  D <-->|"Envelope"| B["Browsers"]
  P <-->|"raw bytes"| T["Tunnel"]
  T <-->|"raw bytes"| C["Serial tools"]
  D --> S[("SQLite")]
```

## State machines
- `DeviceLink`: `OFFLINE -> GREETING -> READY`. Online means the socket is open. Anything the phone sends before `DeviceHello` is ignored.
- `Tunnel`: `IDLE, PHONE_ONLY, CONTROLLER_ONLY, LINKED`. If one side is slow the other is not read, so no byte is lost between phone and controller. Bytes from a controller are thrown away while no phone is there: a flight controller must not get old commands later. A slow listener is disconnected.
- **The port of a tunnel has no login**, so it is off until an admin opens it. `TcpTool` refuses HTTP requests, because any web page can make a browser on the same computer send one. A TCP connection replaces the controller only with its first bytes, so that a port scan does not interrupt anybody. `http.bind` limits the choice `network`.
- A `PhoneLink` counts as a connected phone while one of its paths works. It outlives its paths by 20 s, so that the bytes go on when one comes back. `SwitchedStream` is the same in the app: change both, and `../proto/README.md`, together.
- The native library for UDP is added for the build system only. If it cannot be loaded, the server runs without UDP and says so in `ServerHello`.
- Stream and recording states belong to the phone. The server stores and forwards them and never invents one.

## LAN announcement
- What is announced is in `../proto/README.md`. Each address has its own JmDNS, which announces only that address on its own interface, so a phone on the hotspot never gets the Ethernet address.
- The network is read again every 10 s. An address that went away ends its announcement, a new or failed one is started, and a lasting problem is logged once.
- Docker, virtual machine and VPN interfaces are left out by name in `LanAddresses`, because Java cannot tell them from a real network.
- The mDNS host name is `ussoi-<address>-<port>`, not the computer's name, which Avahi or another server on the same computer may use.
- A server whose name is taken appears as `name (2)`. JmDNS does this.

## Data
- `data/saved-data.key`: the key of `db/SavedDataCipher`, which encrypts the column `data` of `saved_lists` and `saved_items`. Made at the first start and never replaced. Each value is bound to its row, so a migration that changes a device id, kind, key, id or time must encrypt it again.
- `data/ussoi.db`, made at the first start. `users.db` of version 2 is renamed, not converted.
- Schema changes: append an entry to `Database.MIGRATIONS`, never edit a released one. Entries are split at `;`.
- `events` stores a command under the name of its request in the schema, except `open_browse_session`, which is stored as `open_browse` like in older entries (`DeviceSession.commandName`).
- `events` keeps logins, requests with their user, settings and result, and warnings of phones. `telemetry` keeps the readings of every phone as protobuf, at most one a second, unless an admin switches this off: about 2.5 MB a day for a phone that is always online. Both are kept for the days set by an admin, 14 by default, and pruned every hour. SDP, ICE candidates, serial data and downloaded files are never stored; that a phone was looked at, and the path of a download, are.
- `telemetry` and `saved_items` name a phone by its number in `device_numbers`, given at its first login and never used again, because the long `device_id` in each row took more space than the reading.
- After a migration of an existing database the server gives the free space back once (`VACUUM`). Before that it copies the database to `ussoi-schema-N.db`, for its owner only, and deletes the copy after 30 days, because deleted passwords are still in it. All missing migrations run in one transaction. An older server refuses a migrated database.
- **Never change an entry of `MIGRATIONS` that was used**; add a new one. `DatabaseTest` has a fingerprint of each.
- `saved_lists` and `saved_items` (`SavedDataStore`) hold what admins have seen of a phone, as plain protobuf. No time limit: it goes when an admin deletes it or the phone is removed. The log settings do not touch it. A save needs no answer before the message goes on to the browser, because the database thread runs it before anything asked for later. At most 2,000 folders per phone, and no list over 8 MB.
- A room is known by its random `room_key`. `room_id` is what people type on the phone; ID and name are unique, passwords need not be.
- Which rooms a user may enter is in `users.all_rooms` and `user_rooms`. `DeviceStore.allowed` is the only check: anything a user does with a phone gets it from `deviceOf`.
- `workspaces` has one row, the owner's global session: settings and TURN servers belong to it. It has nothing to do with `sessions`, which are logins. `Server` reads its id once at the start and passes it to `SettingsStore`.
- `settings` and `turn_servers` hold what admins change in the web UI. `SettingsStore` keeps the log settings in memory, `IceServerProvider` the TURN servers, which add to those of the config file. TURN passwords are stored as they are, because phones and browsers need them, or credentials made from them. An id is never used again, because browsers remember their choice.
- `events` with the component `alert` are the alerts, with the time of the phone. `push_subscriptions` are the browsers that get them; they end with the user, a new password or Sign out, not with an expired login. The key that signs them is the setting `alerts.pushKey`; a new one would end all subscriptions.
- `users.two_step_secret` is encrypted with `saved-data.key` and bound to the user. If it cannot be read, no code fits. `two_step_last` makes each code work once. `login.twoStepOff` in the config helps a locked-out admin.
- `mcp_links` has one row per phone: the hash of the token to find it, and the token itself encrypted with `saved-data.key`, so that an admin can copy it again. `mcp_shared` is the same for the one link to several phones, which are in `mcp_shared_devices`. A link ends with the phone, and with the admin who made it or their password.
- `tunnel_tokens` holds one token per tunnel and user. It stays the same until the user is removed or gets a new password, or the phone is removed. Logging out does not end it, so that a ground control program keeps running.
- `devices.android_id` tells people that two entries are the same phone (`DeviceStore.replacedDevices`). Never identify a phone, join its data or allow anything by it. It is not logged, and not sent to browsers.
- A phone stays in its room. A login with another room's password gets a 401 until the phone is removed: otherwise one room's password would be enough to take over a phone of another room.
- The last `DeviceHello` and `DeviceState` are saved when the phone connects or leaves and when the stream changes its phase, so a browser sees an offline phone's details also after a restart.

## Rules
- Loggers need a name below `ussoi`, else `logback.xml` hides their INFO lines.
- Never log what is saved or seen of a phone's data.
- Never log a path that begins with `/mcp/`: it holds a token.
- Never log the endpoint of a push subscription: it is a secret address.
- Never log passwords, tokens, cookies, TURN credentials or SDP, and never a whole `Envelope`, `Request`, `StartStream`, `Ok` or `IceServers`. Pass text from outside through `TextUtils.clean` before logging or storing it.
- Every request gets exactly one response: the phone's, or an error after 10 s or when the phone leaves.
- Errors for people are plain sentences that say what to do.
- After changing a route, change `../web/src` and the table above in the same commit.

## Tests
`packaging/` has the icons and the smoke test of the installers. `packaging/linux/` has the menu entry, the systemd service (off by default, user `ussoi`, data in `/var/lib/ussoi`), its test, and the scripts of the `.deb`, which replace those of jpackage because they fail without a desktop.

JUnit 5 in `src/test/java`, about 10 s, no network or fixed port needed.

| Test | Covers |
|---|---|
| `ServerIntegrationTest` | A real server on a free port, not announced, with `TestSocket` clients: login rules, requests, signalling, TURN choice and its encryption, rooms of a user, logs, restart, tunnels and their TCP and UDP ports, remote shell, browsing and downloads, ended logins, removed devices, foreign origins |
| `lan/LanTest` | Which addresses are announced, and when. It sends nothing |
| `tunnel/TunnelTest` | Replacing, listeners, backpressure |
| `tunnel/SwitchedStreamTest` | Changing paths without losing or doubling a byte |
| `shell/ShellLineParserTest` | Typed keys to lines for the log |
| `device/DeviceLogicTest`, `http/HttpLogicTest`, `auth/AuthTest`, `db/DatabaseTest`, `ConfigTest`, `InstalledAppTest` | One class at a time, without a server |

There is no test in this repo that joins the real web UI with the server. After changing either side of the contract, try both together in a browser.
