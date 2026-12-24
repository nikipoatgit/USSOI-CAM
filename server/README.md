# USSOI ground station

Phones connect to this server, and you watch and control them from a browser. It carries the controls, the telemetry and serial data. Video goes straight from the phone to the browser over UDP and never through this server.

The [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases) has installers for Linux, Windows and macOS. To run it from the source you need Java 21. Building the web interface is not necessary: a built copy is in `../web/dist`.

**[Read the guide](https://nikipoatgit.github.io/USSOI-CAM/server/documentation/start.html)**, or its source in [`documentation/`](documentation/). It covers the first login, the settings, a LAN, a VPS or a Cloudflare tunnel, and updates.

## Start

```bash
cd server
./gradlew installDist
./build/install/ussoi/bin/ussoi
```

Open <http://localhost:8080>.

For developers: [CLAUDE.md](CLAUDE.md) and [../proto/README.md](../proto/README.md).
