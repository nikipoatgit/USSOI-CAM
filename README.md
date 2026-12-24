# USSOI

Gives remote access to an Android phone: its camera, telemetry and serial devices, watched and controlled from a browser through a ground station. Video goes straight from the phone to the browser over UDP; telemetry, controls and serial data go through the ground station.

| Folder | Contents |
|---|---|
| [`android/`](android/) | Phone app. Open this folder in Android Studio. [README](android/README.md) |
| [`server/`](server/) | Ground station server, Java and Netty. Open this folder in IntelliJ. [README](server/README.md) |
| [`web/`](web/) | Browser interface, React |
| [`proto/`](proto/) | Messages the three parts exchange |

## Documentation

| Part | How to use it | The code, class by class |
|---|---|---|
| Phone app | [README](android/README.md) | [`android/documentation/`](android/documentation/index.html) |
| Ground station | [README](server/README.md) | [`server/documentation/`](server/documentation/index.html) |
| Browser interface | | [`web/documentation/`](web/documentation/index.html) |
| Messages | [README](proto/README.md) | |

The documentation of the code is a website in each folder. GitHub shows only its HTML source: download the repository and open `index.html` in a browser. It is made from the comments in the code; to make it again, run `doxygen` in `android/` or `server/`, or `npm run docs` in `web/`.

## Start

To start, set up the [ground station](server/README.md), then the [phone app](android/README.md). When you update, update the ground station first.

Releases are on the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases). Those of the ground station are tagged `server-x.y.z`; the others are the app.

Licensed under the terms in [LICENSE](LICENSE).
