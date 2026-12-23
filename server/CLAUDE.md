# server/ (USSOI ground station)

Java 21 Netty server. Phones stream video, telemetry and serial tunnels to it, and it relays them to browsers and external serial tools. It is mostly a relay: it handles auth, roles, caching of a few replies and message logging, and does not decode telemetry or video.

- **Scope:** this folder only. Repo-wide rules are in `../CLAUDE.md`. Messages shared with the phone and browser are in `../proto/README.md`. The browser UI is in `../web/`.
- Written from source (Dec 2026). *(inferred)* marks behaviour that was not tested. Code wins over this file.

## Build and run
Run from `server/`, and open `server/` (not the repo root) in IntelliJ.

| Task | Command |
|---|---|
| Build | `./gradlew build` |
| Run | `./gradlew run` (main class `ussoi.Main`) |

- **No automated tests.** The Gradle `test` task is disabled. `src/test/java/ussoi/Main.java` is a stub.
- **The working directory must be `server/`.** The database is `data/users.db` (created at first start, gitignored, never commit it) and static files are `../web/dist`, both relative. Gradle `run` sets this correctly.
- **All configuration is constants in `UssoiStrings.java`.** There are no arguments, env vars or config file. Ports are 80 and 443, which usually need elevated rights on Linux.
- With `HTTPS_ENABLED = true`, `Main` loads the certificate files before binding port 80. A machine without them cannot start the server. Set it to `false` for local work.
- Versions: Gradle 9.3.1, Netty 4.2.10, Jackson 2.17.1, sqlite-jdbc 3.45.1.0. `gradle/libs.versions.toml` is unused; dependencies are inline in `build.gradle`.

## Directory map
Single Gradle project, no submodules. Java root: `src/main/java/ussoi/`

| Path | Contents |
|---|---|
| `Main.java`, `UssoiStrings.java` | Bootstrap; all constants and command names |
| `Http/` | `HttpPipelineBuilder` (the pipeline), the two initializers, `StaticFileHandler`, `HttpResponseUtil` |
| `SessionHandler/ApiHandler.java` | HTTP route table and session check |
| `SessionHandler/User`, `Room`, `Device` | `UserSession` > `RoomSession` > `DeviceSession` |
| `SessionHandler/Device/PoolRegistry/` | `ControlRegistry`, `StreamRegistry`, `DataRegistry`: live channels per device |
| `SessionHandler/Registry/` | Concurrent maps behind users, rooms and devices |
| `Device/HandleDeviceAuth.java` | Phone login |
| `Security/AuthenticationService/` | `AuthService`, `cookieSessionStore`, `Cryptography`, `WebSocketAuthHandler` |
| `WebApp/` | HTTP handlers for login, home and admin; `DevicePage/UserCommandRouter` (role table) |
| `WebSocket/Route/`, `WebSocket/Handler/` | URI matching and auth; final per-socket handlers |
| `Storage/DB/Database.java`, `SessionHandler/Device/DB.java` | Schema and connections; device inserts |

`Testing/Test_Dummy_device.py` is an outdated fake phone (see Conventions).

## Architecture
```mermaid
flowchart LR
  Phone["Android app"] -->|"POST /api/device/authenticate"| S["Netty server"]
  Phone <-->|"/ws/device/control JSON text"| S
  Phone -->|"/ws/device/stream binary video"| S
  Phone <-->|"/ws/device/data raw serial"| S
  S <-->|"/ws/user JSON text"| B["Browser UI"]
  S -->|"/ws/user/stream binary video"| B
  B -->|"POST /api/*"| S
  S <-->|"/ws/data raw serial"| T["External serial tool"]
  Phone <-.->|"WebRTC media, peer to peer"| B
  S --- DB[("SQLite users.db")]
```

### Pipeline (same on ports 80 and 443)
```mermaid
flowchart LR
  TLS["SslHandler, 443 only"] --> C["HttpServerCodec"] --> A["HttpObjectAggregator 10 MB"] --> API["ApiHandler"] --> P["WebSocketServerProtocolHandler /ws, 8 MB frames"] --> WA["WebSocketAuthHandler"] --> R["WebSocketRouter"] --> F["StaticFileHandler"]
```

- **`WebSocketAuthHandler` does not guard `/ws`.** Netty's handshake handler takes every `/ws` upgrade first (checked in Netty 4.2.7 bytecode; the project uses 4.2.10). Each class in `WebSocket/Route/` does the real check after the 101 response. A new route must check the token itself.
- A rejected client therefore sees a successful open followed by an empty Close, never a 401.
- `WebSocketRouter` acts on `HandshakeComplete`, picks a route by URI prefix, and is replaced by the final handler. `/ws/user/stream` must be tested before `/ws/user`.
- Port 80 serves the full application. It does not redirect; `HttpsRedirectHandler` is unused.
- Netty answers Ping and drops Pong itself. Ping branches in our handlers never run, and pings do not update `lastSeen`.
- Exceptions (same bytecode check): one thrown in `ApiHandler` closes the connection. One thrown in `WebSocketRouter` or `StaticFileHandler` reaches the end of the pipeline, and the socket stays open with nothing serving it.

### Key classes
```mermaid
classDiagram
  class UserSessionRegistry {
    +getInstance()
    +getUserSession()
  }
  class UserSession {
    +addRoom()
    +removeRoom()
    +getDeviceSession()
  }
  class RoomSession {
    +validatePassword()
    +addDevice()
  }
  class DeviceSession {
    +processUserMessage()
    +processDeviceMessage()
    +broadcastToStreamUserPool()
    +getDataRegistryInstance()
  }
  class ControlRegistry {
    +sendToDevice()
    +broadcastToAll()
    +isDeviceConnected()
  }
  class StreamRegistry {
    +broadcastToUsers()
  }
  class DataRegistry {
    +relayFromDevice()
    +relayFromUser()
  }
  class DeviceDataCache
  class UserCommandRouter {
    +route()
  }
  UserSessionRegistry "1" --> "1" UserSession
  UserSession "1" --> "*" RoomSession
  RoomSession "1" --> "*" DeviceSession
  DeviceSession "1" --> "1" ControlRegistry
  DeviceSession "1" --> "1" StreamRegistry
  DeviceSession "1" --> "*" DataRegistry : by tunnel name
  DeviceSession "1" --> "1" DeviceDataCache
  UserCommandRouter --> DeviceSession
```

### Main sequence
```mermaid
sequenceDiagram
  participant P as Phone
  participant S as Server
  participant B as Browser
  P->>S: POST authenticate type getKey
  S-->>P: publicKey, deviceId, challenge
  P->>S: POST authenticate type login with RSA data
  S-->>P: deviceToken
  P->>S: open /ws/device/control with Bearer token
  B->>S: open /ws/user?deviceId=
  Note over B: waits 2 s
  B->>S: get_tunnels, get_params, get_res, get_identity
  alt get_params or get_res already cached
    S-->>B: cached JSON to all browsers
  else
    S->>P: same JSON
    P-->>S: response
    S-->>B: response to all browsers on this device
  end
  loop every 5 s
    P->>S: telem hex
    S-->>B: telem hex
  end
  B->>S: start_stream
  S->>P: start_stream
  P->>S: binary frames on /ws/device/stream
  S-->>B: same bytes on /ws/user/stream
```

## Lifecycle, state and threading
**Lifetimes**
- There is one global `UserSession`. **There is no tenancy:** every logged-in user can see every room and device. Rooms only group devices and hold the enrolment password.
- Rooms and `DeviceSession`s exist in memory only. Users, user sessions and device tokens are in SQLite. One room is hardcoded in the `UserSession` constructor.
- **The server issues a new device id at every phone login.** Each app start is a new `DeviceSession` with empty caches and a new page URL. Old sessions stay in the list as offline.
- `DeviceDataCache` keeps the last `get_params`, `get_res` and `get_identity` reply. Only the first two are served from cache. `tunnels` is never filled, so `get_tunnels` always goes to the phone.
- `DataRegistry` objects are created once, from the first `get_tunnels` reply. Tunnel tokens do not change after that.
- A new device control, stream or data socket closes the previous one. A second controlling user on a tunnel kicks the first. Listeners receive both directions.
- One login session per user: a new login replaces the old token. Sockets that are already open stay open.
- A user's role is read when the control socket opens and does not change for that socket.

**Threads**
- One boss thread and the default Netty worker group. **Every handler, database call, RSA operation and file read runs on a worker event loop.** Blocking there delays other clients on the same loop.
- A device's three sockets and each browser's sockets can be on different loops. Treat anything in `DeviceSession` as shared between threads.
- `DeviceSession.dataRegistryMap` and the `DeviceDataCache` fields are plain, unsynchronized fields. Do not build more on them without fixing that.
- `Database.getConnection()` returns one shared static connection, and callers close it with try-with-resources. This is not safe under concurrency (see Known issues). Use `getNewConnection()` in new code.

**Buffers**
- `SimpleChannelInboundHandler` releases the inbound message. Pass HTTP requests on with `req.retain()`, and send frame content with `buf.retainedDuplicate()`. The current relay paths do this correctly.

## HTTP contract
- Everything under `/api` is POST with JSON. The route key is the exact `req.uri()`, so a query string gives 404.
- Every route except user login and device authenticate needs a valid `session` cookie.
- Error bodies are bare JSON strings, not objects. Room and user changes return HTTP 200 even for `NACK`.

| Route | Role | Request | Response |
|---|---|---|---|
| `/api/user/login` | none | `{userId,userPass}`, or empty with a cookie | `{ok:true}` and `Set-Cookie: session` |
| `/api/user/devices` | any user | `{intent:"getDevices"}` | `[{roomId,roomName,devices:[{d_Name,d_Id,d_Stat}]}]` |
| `/api/user/rooms` | any user | `intent`: `addRoom` with `roomId,roomName,roomPassword`; `removeRoom` with `roomId`; `getRoom` | `{reqId,status:"ACK"/"NACK",type,message}`; `getRoom` returns `[{roomId,roomName}]` |
| `/api/admin` | ADMIN | `{type:"user",cmd:"get"}`, `cmd:"add"` with `user_id,username,password,role`, `cmd:"delete"` with `user_id`, `{type:"device",cmd:"get"}`, `{type:"ws",cmd:"get"}` | users: `{users:[...]}`; device: as getDevices; ws: below |
| `/api/device/authenticate` | none | `{type:"getKey"}` | `{publicKey,deviceId,challenge,expiresAt}` |
| same | none | `{type:"login",deviceId,deviceName,data}` | `{deviceToken,deviceId}` |

- Login `data` is base64 RSA-OAEP (SHA-256, MGF1 with SHA-256) of `{roomId,roomPwd,challenge,timestamp}`. The timestamp may differ from server time by 30 s at most. The RSA key pair is new for each server process. `expiresAt` is not enforced.
- Admin `ws` returns `[{r_id,r_name,devices:[{d_id,d_name,control:{admins,operators,viewers,device},stream:{same},tunnel:[{t_name,t_token}]}]}]`. It is the only API that returns tunnel tokens.
- A logged-in non-admin gets 401 (not 403) from `/api/admin`. User list fields `last_login` and `active` are placeholders.
- The session cookie is `HttpOnly; SameSite=Strict`, 7 days, without `Secure`. The server never expires sessions.

## Database
SQLite at `data/users.db`. Tables are created in `Database.init()` with `CREATE TABLE IF NOT EXISTS`; there are no migrations.

| Table | Use |
|---|---|
| `usersIdAndPassword` | users, roles, password hashes |
| `userSessions`, `deviceSessions` | tokens, never pruned |
| `devices` | one row per phone login |
| `messages` | JSON text of control traffic, never read or pruned. Direction 0 is user to device, 1 is device to user |
| `serialData`, `stream` | created but never written |

- `DB.insertTelemetry` writes to a `telemetry` table that does not exist. It is unreachable today because `DataRegistry` gets a null callback. Fix the table name before enabling serial logging.

## Known issues (confirmed in code, not yet fixed)
**High**
- Tunnels do not work with the current app: reply shape, start parameter and data socket URL all differ. The unmerged branch `origin/tunnel-fix` matches this server, except for the swapped success reply.
- The shared static connection can be closed by one loop while another uses it. An HTTP request then loses its connection. A WebSocket can stay open with no handler, so a phone believes it is connected.
- After a server restart, phones retry with a token whose `DeviceSession` is gone and never log in again *(retry behaviour inferred)*.

**Medium**
- `ControlRegistry.TIMEOUT` is 3.5 s but telemetry arrives every 5 s, so idle devices show Offline about 30% of the time.
- No backpressure in `StreamRegistry` or `DataRegistry`; a slow viewer makes outbound buffers grow.
- Every control message is written to SQLite on the event loop.
- Each `DeviceSession` opens three connections (two unused), and sessions are never removed.
- The tunnel list is fixed by the first `get_tunnels` reply. A phone that opens a data socket earlier is refused.

**Low**
- `get_params` and `get_res` replies are cached without checking `type`, so an error reply sticks for that `DeviceSession`.
- `addUser` does not validate the role, and does not trim the password although login does.

## Conventions and gotchas for editing
- **Adding a command:** add the constant in `UssoiStrings`, put it in `PRIVILEGED_COMMANDS` or `PUBLIC_COMMANDS` in `UserCommandRouter`, then follow the steps in `../proto/README.md` for the browser and phone. If it is in both lists, everyone gets it.
- **Adding an HTTP route:** register it in `ApiHandler.API_ROUTES`. The session check is automatic; the role check is not.
- **Adding a WebSocket route:** add a class in `WebSocket/Route/`, call it from `WebSocketRouter` in the right prefix order, and validate the token there.
- **Naming traps:** stream mode `HFH264` carries JPEG on the wire. UI mode `mse` means a canvas player (WebCodecs or JPEG); MediaSource is not used.
- Dead code: `HttpsRedirectHandler`, `Log`, `RoomBody`, `StreamMode`, `extractCmd`, the role map in `UserSessionRegistry`.
- `Test_Dummy_device.py` defaults to port 8000, sends telemetry every 3 s (which hides the offline bug), uses the old tunnel shape, does not handle `webrtc_sdp`, `get_identity` or `get_info`, and sends video without the 9-byte header.

## Stale docs
| File | Problem |
|---|---|
| `README.md`, `doc/` | Describe the old Django server (port 8000, `gs_config.json`, `db.sqlite3`) |
| `ussoi-request-response-state.md` | Wrong shapes for getDevices, admin device and ws; wrong telemetry envelope and interval; old tunnel list. Its telemetry offset table is correct |
| `output/*.puml` | Older class layout, port 8000 |
| Comments in `Main`, `HttpPipelineBuilder`, `ServerHttpsInitializer` | Say port 80 only redirects. The comment in `ServerHttpInitializer` is right |
| Comments on the boolean arguments in `HttpPipelineBuilder` | Wrong order. Real order: allowExtensions, max frame, allowMaskMismatch, checkStartsWith, dropPongFrames |

## Planned: Protocol Buffers
Status and decisions are in `../CLAUDE.md`. Places to change on this side: `UserControlHandler`, `DeviceControlHandler`, `UserCommandRouter`, `DeviceSession`, `ControlRegistry`, `DeviceDataCache` (all typed on `JsonNode`) and the `messages.json` text column.
