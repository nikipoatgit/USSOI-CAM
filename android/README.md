# USSOI phone app

Turns an Android phone into a camera and device you can reach and control from anywhere. The phone connects to a [ground station](../server/) and is operated from a browser. It offers:

- **Live video** straight from the phone to the browser over UDP, in one of two modes: *WebRTC* (adapts to the network, with optional sound) or *H.264 over UDP* (no sound; also for high frame rates, if the camera has them).
- **Recording** on the phone, independent of the live video and of the network.
- **Several cameras** in one picture, and recorded at the same time, if the phone can run them together. USB cameras work on phones where Android itself supports them.
- **Telemetry**: position, battery, temperature, network and signal strength.
- **Serial tunnels**: the bytes of a serial device on USB or Bluetooth, for example a flight controller, forwarded unchanged to the ground station.

It keeps working with the screen off. Android shows a notification while it runs.

**[Read the guide](https://nikipoatgit.github.io/USSOI-CAM/android/documentation/setup.html)**, or its source in [`documentation/`](documentation/).

## Build

Open this folder (`android/`, not the repository root) in Android Studio, or run:

```bash
./gradlew assembleDebug
```

Details for developers are in [CLAUDE.md](CLAUDE.md). The messages on the network are described in [../proto/README.md](../proto/README.md).
