# USSOI phone app

Turns an Android phone into a camera and device you can reach and control from anywhere. The phone connects to a [ground station](../server/) and is operated from a browser. It offers:

- **Live video** straight from the phone to the browser over UDP, in one of two modes: *WebRTC* (adapts to the network, with optional sound) or *H.264 over UDP* (no sound; also for high frame rates, if the camera has them).
- **Recording** on the phone, independent of the live video and of the network.
- **Telemetry**: position, battery, temperature, network and signal strength.
- **Serial tunnels**: the bytes of a serial device on USB or Bluetooth, for example a flight controller, forwarded unchanged to the ground station.

It keeps working with the screen off. Android shows a notification while it runs.

## Install

You need Android 7.0 or newer and a USSOI 3 ground station. Versions 1.x and 2.x of either side do not work with version 3.

Take the APK from the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases), or build it (see below).

## Set up

1. Under **Ground station**, tap yours. The app lists every USSOI server it finds on this Wi-Fi. It never connects by itself.
   For a server on the internet, or one that is not listed, tap **Enter address** and type it, for example `https://station.example.com` or `http://192.168.1.10:8080`. Without `http://` or `https://` the app uses https. Plain http is not encrypted: use it only on a network you trust. An https server needs a certificate that Android trusts.
2. Enter the **room** and **room password** that the administrator of the ground station gave you.
3. Press **Start** and allow what Android asks for. When the state is *Online*, the phone appears in the browser. The operator starts video, recording and tunnels from there.

If the screen says that something **needs attention**, tap it. Each entry says what does not work without it. Recording needs a folder; the app puts `videos` and `log` in it.

**Settings** has the name of this phone, the folder for recordings and the serial devices: use **Add USB** (plug it in first) or **Add Bluetooth** (pair it in Android's settings first). Press **Stop** before you change the name or a serial device.

## Connect a serial device

![Flight controller connected over USB, or over a Bluetooth serial module](doc/ussoiUseExample.png)

Use USB or Bluetooth. The picture shows the wiring with a flight controller as the example; the phone screen in it is from an older version. Most phones cannot charge while they power a USB device.

- **USB:** a device or adapter with a serial chip known to [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android), or a USB CDC device. Set the baud rate to that of the device.
- **Bluetooth:** a classic serial (SPP) module such as the HC-05. Bluetooth Low Energy does not work.

If the cable or the network fails, the tunnel closes and the phone keeps trying to open it again.

## Remote shell

With **Allow remote shell** in Settings, an admin of the ground station can run commands on this phone from the browser. It is off until you turn it on, and turning it off ends an open shell. While one is open, the main screen shows it. The commands have the rights of this app: they cannot change Android itself or read the data of other apps. For Downloads and photos, also allow **Access to all files**.

## Phone data

Under **Phone data** in Settings you choose what an admin of the ground station may look at: **Files**, **Messages** (SMS), **Notifications** and **Contacts**. All are off until you turn them on, and turning one off counts at once. The admin can read these and download files and folders, but change nothing. While somebody looks, the main screen shows it.

Android asks for its own permission for each. If it blocks one, tap **Open** at *Blocked by Android?*, choose *Allow restricted settings* in the menu at the top, and try again. With Notifications on, the app keeps the last 2,000 on the phone and deletes them when you turn it off.

## If something does not work

| What you see | What to do |
|---|---|
| The server refused this phone | Check room and password, and that app and server have the same version |
| The ground station is not listed | Phone and server must be on the same network, and some guest Wi-Fi networks keep devices apart. Use **Enter address** |
| It is listed, but there is no connection | A firewall on the server computer probably blocks its port, 8080 by default |
| No connection, trying again | The line below it gives the reason. Check the address and the network |
| Online, but no video | A firewall blocks UDP between phone and browser. Use another network, or let an administrator add a TURN server on the ground station. If one is there, set *TURN servers* to *All servers* under *Network* in the browser |
| It stops when the screen is off | Allow *Background use* under Needs attention. Some makers have an extra battery setting |
| It does not come back after the phone restarts | Turn on *Stay connected* in Settings and allow *Auto launch* if it is listed there. Unlock the phone once. After *Force stop*, open the app |

Logs are in the `log` folder inside the folder you chose.

## Build

Open this folder (`android/`, not the repository root) in Android Studio, or run:

```bash
./gradlew assembleDebug
```

Details for developers are in [CLAUDE.md](CLAUDE.md). The messages on the network are described in [../proto/README.md](../proto/README.md).
