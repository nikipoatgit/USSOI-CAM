# Mock phone

A program that behaves like a phone with four cameras, to try the web UI without one. The server and the browser see an ordinary phone. It needs Node 24, Google Chrome and `npm ci` in `web/`.

## Start

1. Start the ground station and add a room.
2. In `web/`:

   ```sh
   USSOI_ROOM=myroom USSOI_ROOM_PASSWORD=... node mock-phone/index.js
   ```

3. Open the phone **Mock phone** in the web UI, and the control page on <http://127.0.0.1:8091>.

Ctrl+C ends it, with its Chrome.

| Variable | Default | |
|---|---|---|
| `USSOI_SERVER` | `http://localhost:8080` | Address of the ground station |
| `USSOI_ROOM`, `USSOI_ROOM_PASSWORD` | | A room of it |
| `USSOI_CONTROL_PORT` | `8091` | Port of the control page, for this computer only |
| `USSOI_DEVICE_ID` | kept in `device-id.local` | A UUID. A second mock phone needs its own, and its own port |
| `USSOI_DEVICE_NAME` | `Mock phone` | |
| `USSOI_CHROME` | `google-chrome` | Name or path of Chrome |

On the control page you can unplug and plug in the USB cameras, make the phone hot or the link weak, and take the phone offline for 10 s.

## What is real

- Login, control socket and all messages, with the refusals of `../../proto/README.md`.
- The video, in both modes: a headless Chrome draws the cameras, encodes the picture and sends it over WebRTC.
- The places of the cameras, the smaller rate of small ones, pause, bitrate, sound and rotation.

## What is only pretended

- **Recordings.** There are only states, names and sizes, no files.
- **Cameras.** Their pictures are drawn in code: a road, a ball, a radar and fish.
- **Sound** is a quiet tone.
- **A hot phone and a weak link.** They change what the phone does, not the computer or the network.
- **Times** for opening a camera, a file or another view, and all readings.
- Changes of the view that come quickly are done one after the other. The app may refuse one with "try again in a moment" instead.
- Tunnels, remote shell and files are refused.

It says nothing about how fast a real phone is, or how many cameras it can handle.

## Files

`index.js` starts all. `Phone.js` joins `Connection.js`, `cameras.js`, `Stream.js` and `Recordings.js`. `video/` is the page that `ChromePage.js` runs in Chrome, `control/` the control page of `controlServer.js`. `mockPhone.test.js` runs with `npm test`.
