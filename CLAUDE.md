# USSOI

A phone (UAV camera and telemetry node) streams video, telemetry and USB/Bluetooth serial data to a ground station, which relays it to browsers. This is the only active repo; the old `GS_For_USSOI` was imported here at commit d0f302b and is being retired.

## Layout

| Folder | What | Open in | Details |
|---|---|---|---|
| `android/` | Phone app, Java | Android Studio | `android/CLAUDE.md` |
| `server/` | Ground station, Java 21 Netty | IntelliJ | `server/CLAUDE.md` |
| `web/` | Browser UI, React + Vite | any editor | `web/CLAUDE.md` |
| `proto/` | Messages shared by all three | | `proto/README.md` |

## Boundaries (owner's rule)

- **Everything that belongs to a part stays in its folder**: code, build files, wrapper, IDE settings, docs, images. Nothing leaks into another part.
- The root holds only this file, `README.md`, `LICENSE` and `.gitignore`. There is no root build; do not add one.
- `android/` and `server/` are separate Gradle projects with different Gradle versions. Do not share build files between them.
- The parts connect in two places only: the messages in `proto/`, and `web/dist`, which the server serves.
- Read `proto/README.md` before changing anything sent over the network. Change it and every affected side in one commit.

## Working here

- Run commands from inside the part's folder.
- Branches made before the move (such as `origin/tunnel-fix`) use the old paths. Merge them with `git merge -X subtree=android <branch>`; a plain merge conflicts.
- **The GitHub repo is public.** Never commit databases, keys, tokens or passwords. Open security problems go in `SECURITY_TODO.local.md` (gitignored), not in tracked files.

## Direction

Decided:
- **3.0.0 is the next version** and the first real release; everything before it (1.x, 2.x) was a prototype. Work happens on the `v3` branch and `main` stays stable until 3.0.0 is ready.
- One version number for all parts. Change it together in `android/app/build.gradle.kts` (`versionName`, and `versionCode` = major*10000 + minor*100 + patch), `SaveInputFields.USSOI_version`, `server/build.gradle` and `web/package.json` (with its lock file).
- **WebRTC is the only video mode in 3.0.0.** Other ways of streaming come later, so keep the design open for them.
- Proper debugging support and versioning on every side, including the messages. The web UI's look is discussed later.
- One repo, with the four folders above.
- The whole application will be redesigned, **Android first**; the server and web then follow the Android design.
- Internal messages move to Protocol Buffers, with the schema in `proto/` as the single source for all sides.

Not decided, ask the owner:
- Which other features stay, and whether the H264 and HFH264 code is deleted or parked.
- What moves to protobuf. Suggested: commands, telemetry and signalling over the existing WebSockets; video and tunnel bytes stay raw; login, rooms and admin stay JSON.
- Whether old app versions must keep working.
- Whether several people can watch over WebRTC at once.
- Whether to merge `origin/tunnel-fix` or replace it in the redesign.

Nothing of the redesign or protobuf is implemented yet.
