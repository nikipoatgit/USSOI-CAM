# Video settings

Press **Settings** on the page of a phone. Your choices are kept in this browser, separately for each phone.

Camera and bitrate can change while the video runs, the camera only in WebRTC. For everything else, press **Stop** first.

## Mode

| Mode | Use it for |
|---|---|
| WebRTC, with sound | Most cases. It adapts to the network |
| H.264, no sound | A fixed size and frame rate on a good network |
| H.264, high frame rate | Fast movement. It is listed only if a camera of the phone can do it |

The two H.264 modes need a current Chrome or Edge, and a page opened over HTTPS or on `localhost`. If they are grey, the reason is below them. An admin can [set up HTTPS](../../server/documentation/hosting.md).

## Picture and sound

- **Camera**, **Size** and **Frames per second** offer only what the phone can do. With [several cameras](watch.md#several-cameras) there is no *Camera* here, and size, rate and bitrate are those of the whole picture.
- **Bitrate**: leave it on *Automatic* unless you have a reason. Higher is sharper, but needs a better network.
- **Sound** is for WebRTC only. Turn it on before you press Start, then press **Listen**.

## TURN servers

A TURN server passes the video on when phone and browser cannot reach each other directly. Under **Network**, *All servers* is right for nearly everyone. *Selected servers* limits the choice, and *None* allows only a direct path.
