# USSOI

Gives remote access to an Android phone: its camera, telemetry and serial devices, watched and controlled from a browser through a ground station. Video goes straight from the phone to the browser over UDP; telemetry, controls and serial data go through the ground station.

| Folder | Contents |
|---|---|
| [`android/`](android/) | Phone app. Open this folder in Android Studio. [README](android/README.md) |
| [`server/`](server/) | Ground station server, Java and Netty. Open this folder in IntelliJ. [README](server/README.md) |
| [`web/`](web/) | Browser interface, React |
| [`proto/`](proto/) | Messages the three parts exchange |

## Documentation

**[Read the documentation](https://nikipoatgit.github.io/USSOI-CAM/)**: how to set up the ground station and the phone, and how the code works.

Each part keeps its pages in its own folder: [`android/documentation/`](android/documentation/), [`server/documentation/`](server/documentation/) and [`web/documentation/`](web/documentation/). To correct one, press *Edit on GitHub* at its top.

To start, set up the [ground station](https://nikipoatgit.github.io/USSOI-CAM/server/documentation/start.html), then the [phone app](https://nikipoatgit.github.io/USSOI-CAM/android/documentation/setup.html). When you update, update the ground station first.

Releases are on the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases). Those of the ground station are tagged `server-x.y.z`; the others are the app.

Licensed under the terms in [LICENSE](LICENSE).
