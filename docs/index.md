# USSOI

USSOI gives remote access to an Android phone: its camera, telemetry and serial devices, watched and controlled from a browser.

It has three parts:

- The **phone app** sends video, telemetry and serial data.
- The **ground station** is a server that you run. Phones and browsers connect to it.
- The **browser interface** comes from the ground station. There is nothing to install.

Video goes straight from the phone to the browser over UDP. Everything else goes through the ground station.

## Where to begin

1. [Start the ground station](../server/documentation/start.md).
2. [Set up the phone](../android/documentation/setup.md).
3. [Watch and control the phone](../web/documentation/watch.md) in the browser.
4. To reach it from outside your network, [choose a setup](../server/documentation/hosting.md).

```{toctree}
:caption: Ground station
:hidden:

../server/documentation/start
../server/documentation/hosting
../server/documentation/settings
../server/documentation/turn-servers
../server/documentation/serial-tunnel
../server/documentation/shell-and-files
../server/documentation/mcp
../server/documentation/update
../server/documentation/troubleshooting
```

```{toctree}
:caption: Phone app
:hidden:

../android/documentation/setup
../android/documentation/serial-devices
../android/documentation/admin-access
../android/documentation/troubleshooting
```

```{toctree}
:caption: Browser
:hidden:

../web/documentation/watch
../web/documentation/video-settings
../web/documentation/recording
../web/documentation/events
```

```{toctree}
:caption: Developers
:hidden:

../web/documentation/development
../server/documentation/release
../android/documentation/release
../proto/README
Code of the phone app <https://nikipoatgit.github.io/USSOI-CAM/code/android/>
Code of the ground station <https://nikipoatgit.github.io/USSOI-CAM/code/server/>
Code of the browser interface <https://nikipoatgit.github.io/USSOI-CAM/code/web/>
```
