# USSOI

Remote access to a phone: its camera, telemetry and serial devices. Drones are one use, not the product, so nothing the user reads presents it as a drone app. The phone sends telemetry and USB/Bluetooth serial data to a ground station, which relays them to browsers and serial tools. Video goes straight from the phone to the browser. This is the only active repo; the old `GS_For_USSOI` was imported here at commit d0f302b and is being retired.

## Layout

| Folder | What | Open in | Details |
|---|---|---|---|
| `android/` | Phone app, Java | Android Studio | `android/CLAUDE.md` |
| `server/` | Ground station, Java 21 Netty | IntelliJ | `server/CLAUDE.md` |
| `web/` | Browser UI, React + Vite | any editor | `web/CLAUDE.md` |
| `proto/` | Messages shared by all three | | `proto/README.md` |
| `docs/` | Home page and settings of the documentation website | any editor | "Working here" |

## Boundaries (owner's rule)

- **Everything that belongs to a part stays in its folder**: code, build files, wrapper, IDE settings, docs, images. Nothing leaks into another part.
- The root holds only this file, `README.md`, `LICENSE`, `.gitignore`, `docs/` (joins the documentation of the parts) and `.github/` (publishes it, and builds the app and the installers of the server). There is no root build; do not add one.
- `android/` and `server/` are separate Gradle projects with different Gradle versions. Do not share build files between them.
- The parts connect in two places only: the messages and version numbers in `proto/`, and `web/dist`, which the server serves.
- Read `proto/README.md` before changing anything sent over the network. Change it and every affected side in one commit.

## Working here

- Run commands from inside the part's folder.
- **Code comments are the documentation** (Javadoc and JSDoc; each part makes a website from them, see its CLAUDE.md; never commit it). Every class and exported function says what it is for; every method that others use says what a caller must know: units, null, thread, order of calls. Simple English, short sentences, no comment that only repeats the name. A Java package is described in its `package-info.java`. Change the comment with the code.
- **Guides for people** are Markdown pages in the `documentation/` folder of each part; the READMEs stay short. `docs/` only joins them into one website with Sphinx (`docs/index.md` is its menu: add new pages there). GitHub builds and publishes it only when the owner starts the workflow **Documentation** by hand, together with the websites of the code comments. Change a page with the behaviour it describes.
- Branches made before the move use the old paths. Merge them with `git merge -X subtree=android <branch>`; a plain merge conflicts.
- **The GitHub repo is public.** Never commit databases, keys, tokens or passwords. Open security problems go in `SECURITY_TODO.local.md` (gitignored), not in tracked files.

## Look and feel (owner's rule)

The UI is minimal and simple on every side: uncluttered, and easy to use without explanation. When unsure, choose the plainer option. The inspiration is the owner's Widget Overlay app: flat, quiet, greys only. That app is white; the web UI stays dark, and the phone app follows the phone's light or dark setting.

- **One screen, one main task.** Its main action is the most visible thing on it. Everything needed now is visible; everything rarely needed is one tap away behind a clearly named control. Never more than two levels.
- **Fewer choices.** A good default beats another option. If the software can find something out by itself, do not ask for it.
- **Nothing important is hidden.** Connection state, recording, errors and Stop are always in view. Minimal means no noise, not missing information.
- **Flat.** Separate areas with space or a thin line, never boxes inside boxes. No gradients, shadows, badges with borders or decoration.
- **Greys carry the design.** Colour only says something about state: green is live or online, amber needs attention, red is an error or recording. Never colour alone, always with a word. Blue marks the keyboard focus and nothing else.
- **Few text sizes, one font family**, the system's sans-serif. Fixed-width digits for values that change.
- **Plain, short words.** Labels stay visible outside the field, with errors next to what they concern. No help text that repeats the label.
- **Accessible:** touch targets of at least 48 dp on the phone, text contrast of at least 4.5:1, scalable text, one column for forms.

Sources: NN/g on [minimalist design](https://www.nngroup.com/articles/aesthetic-minimalist-design/), [progressive disclosure](https://www.nngroup.com/articles/progressive-disclosure/) and [form load](https://www.nngroup.com/articles/4-principles-reduce-cognitive-load/), and the [Android accessibility guide](https://developer.android.com/design/ui/mobile/guides/foundations/accessibility).

## Direction

Decided:
- **3.0.0 is released** (2026-12-30, tags `3.0.0` and `server-3.0.0`) and is the first real release; everything before it (1.x, 2.x) was a prototype. Later versions must work with it, see "Versions" in `proto/README.md`.
- **One version number for all parts, only in `proto/version.properties`** (and `web/package.json` with its lock file, which a test compares). The app, server and database must survive updates in any order: read "Versions" in `proto/README.md` before changing messages, routes, tables or anything stored. A patch never changes them in an incompatible way.
- App and server releases share this repository. Server releases are tagged `server-x.y.z`, so that the app's update check skips them; app releases are tagged `x.y.z`.
- **Two video modes, both over UDP and never through the server:** `WEBRTC` (adaptive, with audio) and `H264_UDP` (MediaCodec H.264 over an unreliable WebRTC data channel, for high frame rates). If there is no UDP path the stream fails; there is no fallback. The web UI offers three choices: WebRTC, H.264, and H.264 at a high frame rate, the last only when the phone has a high speed camera. The last two are both `H264_UDP`. Video over WebSocket and the JPEG mode are removed.
- **State machines** drive the connection, stream, recording and tunnels; state is pushed as snapshots, never guessed from replies.
- Must work on a LAN, on a public VPS and behind a Cloudflare tunnel.
- Proper debugging support and versioning on every side, including the messages.
- One repo, with the four folders above.
- **Names in the contract follow the usual standards** (see the top of `proto/README.md`), and a thing has the same name on every side. Stored names (database, phone settings, browser storage) stay when a name in the code changes.
- The messages are Protocol Buffers, with the schema in `proto/` as the single source for all sides. Control messages, telemetry and signalling are protobuf over the WebSockets. Serial tunnel bytes stay raw, or travel in the packets of "Serial tunnels" in `proto/README.md` when UDP is used; login, rooms and admin stay JSON. No compatibility with 1.x and 2.x apps.
- **Tunnels travel between phone and server over WebSocket, UDP or UDP through TURN**, as the operator chooses. Automatic keeps UDP and WebSocket open, prefers UDP, and changes without losing a byte. UDP is a WebRTC data channel to the server.
- Programs reach a tunnel by WebSocket with a token, or by a plain TCP and UDP port of the server. The port has no login: off by default, opened by admins only, for the server's own computer or for the network.
- One stream owner at a time per phone.
- On a weak link video gives way, so that control, telemetry and tunnels keep working.
- Passwords and TURN credentials travel only encrypted, also without HTTPS.
- Roles are viewer, operator and admin. Only admins add rooms, users and TURN servers, and choose which rooms a user may enter. Operators choose the TURN servers of a stream by name.
- The phone can run unattended for a long time: *Stay connected* starts the app again after a reboot, an update or a kill.
- **Events:** the phone watches itself by rules that it keeps in its own settings, so they are the same in every room. Operators and admins change them, in the browser only, in place of the video; the app has no settings for them and only keeps the last choice. An alert is basic or with sound. The server notices that a phone is offline, keeps all events and sends them to browsers by Web Push. SOS as sound or light, by hand or by an event.
- **Two-step login** with an authenticator app, for admins who switch it on.
- **MCP:** an admin can make one link for several phones, which they tick, and one for each single phone. It lets an AI agent look at the phones. Each link has four ticks for more: control (everything an operator can do, also live video, which starts in a page that the admin has open), pictures, files and the shell; only control is ticked at first. Files and the shell also need their switch in the app, but no password. Never messages, calls, notifications or contacts. The link brings its own skills. Off until a link is made.
- Remote shell on the phone: admins only, off by default in the app, on sockets of its own that give way to the control socket.
- **Messages (SMS), calls, notifications and contacts are switched on** (owner, 2027-01-01; they were off from 2026-12-24): `personalData` in `android/app/build.gradle.kts` and `PERSONAL_DATA` in `web/src/core/features.js`, both `true`. Change both together. The owner wants to try new ways of signalling with them; this is experimental and not designed yet. Until then they are read only.
- Files, messages (SMS), the call log, notifications and contacts of the phone: admins only, read only, with one switch for each in the app, all off by default. The admin's password is asked once for each visit. What an admin has seen is saved on the server, so that it can be read again while the phone is offline and only what is new is sent: folder lists, contacts, and every message, call and notification, until an admin deletes it or the phone is removed. Downloads stream through the server and are never stored there; folders come as ZIP files. All of it except downloads is encrypted between phone, server and browser, also without HTTPS.

## After 3.0.0

Everything under "Direction" is built, and `proto/baseline.binpb` holds the messages of 3.0.0. Still open: test on real phones what is listed at the end of `android/CLAUDE.md`.
