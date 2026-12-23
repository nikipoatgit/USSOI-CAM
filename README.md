# USSOI

Gives remote access to an Android phone: its camera, telemetry and serial devices, watched and controlled from a browser through a ground station. Video goes straight from the phone to the browser over UDP; telemetry, controls and the serial data of a flight controller go through the ground station.

| Folder | Contents |
|---|---|
| [`android/`](android/) | Phone app. Open this folder in Android Studio. [README](android/README.md) |
| [`server/`](server/) | Ground station server, Java and Netty. Open this folder in IntelliJ. [README](server/README.md) |
| [`web/`](web/) | Browser interface, React |
| [`proto/`](proto/) | Messages the three parts exchange |

To start, set up the [ground station](server/README.md), then the [phone app](android/README.md). Both must have the same version.

Releases are on the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases). Those of the ground station are tagged `server-x.y.z`; the others are the app.

Licensed under the terms in [LICENSE](LICENSE).
