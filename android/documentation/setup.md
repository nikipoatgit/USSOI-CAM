# Set up the phone

## Install

You need Android 7.0 or newer and a USSOI 3 ground station. Versions 1.x and 2.x of either side do not work with version 3.

Take the APK from the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases), or build it (see [Build](https://github.com/nikipoatgit/USSOI-CAM/tree/main/android#build)).

## Connect to the ground station

1. Under **Ground station**, tap yours. The app lists every USSOI server it finds on this Wi-Fi. It never connects by itself.
   For a server on the internet, or one that is not listed, tap **Enter address** and type it, for example `https://station.example.com` or `http://192.168.1.10:8080`. Without `http://` or `https://` the app uses https. Plain http is not encrypted: use it only on a network you trust. An https server needs a certificate that Android trusts.
2. Enter the **room** and **room password** that the administrator of the ground station gave you.
3. Press **Start** and allow what Android asks for. When the state is *Online*, the phone appears in the browser. The operator starts video, recording and tunnels from there.

The app shows each camera that records. *Waiting for camera* means that a USB camera was unplugged: its file is saved, and recording goes on in a new file when it is plugged in again.

If the screen says that something **needs attention**, tap it. Each entry says what does not work without it. Recording needs a folder; the app puts `videos` and `log` in it.

**Settings** has the name of this phone, the folder for recordings and the serial devices: use **Add USB** (plug it in first) or **Add Bluetooth** (pair it in Android's settings first). Press **Stop** before you change the name or a serial device.
