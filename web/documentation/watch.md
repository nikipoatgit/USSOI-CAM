# Watch and control a phone

You need a browser, the address of the ground station, and an account with the role *operator* or *admin*. A *viewer* sees the data of a phone, but no video and no controls.

## Open a phone

1. Open the address of the ground station and sign in with your **User ID** and **Password**.
2. **Phones** lists the rooms you may enter and the phones in them. Select one that is *Online*.

The top line of its page always shows the connection:

| It says | Meaning |
|---|---|
| Online | The phone can be used |
| Phone offline | The ground station has no connection to the phone |
| Connecting, Reconnecting | This page is looking for the ground station. It keeps trying by itself |
| Disconnected | This page has stopped trying. The reason is below the video, next to **Connect again** |

## Start the video

Press **Start**. The first time, the phone uses WebRTC without sound. To change that, see [Video settings](video-settings.md).

While the video runs, its frame rate, its bitrate and the delay of the network are shown on it. These controls appear below it:

| Control | What it does |
|---|---|
| Stop | Ends the video |
| Pause, Resume | Holds the video without ending it |
| Rotate | Turns the picture by 90 degrees. WebRTC only |
| Light on, Light off | The light of the camera, if it has one. Only while one camera fills the picture. It goes off when the camera closes |
| Zoom | The same for zoom |
| Save picture | Saves the picture as it is now, in the size of the video |
| Camera | Changes to another camera of the phone. WebRTC only, and not while the phone records |
| Slide, Grid, Layout | Only for a phone with [several cameras](#several-cameras) |
| Listen, Stop listening | Turns the sound on or off in this browser |
| Mute mic, Unmute mic | Turns the microphone of the phone off or on |
| Full screen | Fills the screen. The controls stay in view. With several cameras it is below the video, else on it |

*Listen* and *Mute mic* are there only when **Sound** was on in the settings before you pressed Start.

Closing the page also ends the video. A recording goes on.

**One operator at a time** can stream from a phone. If somebody else does, wait until they stop. An admin can press **Take over**, which ends the other stream.

## Several cameras

Some phones can use several cameras at once: their own, and USB cameras on a hub. This is experimental. On all other phones there are no *Slide* and *Grid*.

You always get one video. The phone joins the cameras into one picture, so more cameras do not need more connections.

### One camera at a time

**Slide** fills the picture with one camera. Its name and position are at the bottom left, for example *USB 2, 3 of 4*.

Change the camera with the arrows at both edges of the video. Or press the left or right arrow key, as long as you are not in a field or in the side panel. Unplugged cameras are left out.

You can do this before you press **Start**, too.

### Several cameras in one picture

Press **Grid**, then **Layout**:

- **Equal**: all have the same size.
- **One large**: the first is large, the others are small beside it.
- **Side by side**: the first two are large, the others are small below them.
- The ticks below choose which cameras are in the picture. A camera that the phone cannot run beside the others cannot be ticked.

Every change applies at once and does not interrupt the video. A larger place gets more detail.

#### Change places

Drag one camera onto another, with the mouse or a finger. Or select one with a click or Enter, then the other. Escape cancels.

The page says *Changing* until the phone shows the new picture, which takes a moment.

A recording does not depend on the picture, see [Record on the phone](recording.md#several-cameras).

## When the connection is weak

The phone lowers the quality of the video first, so that the controls, the telemetry and the serial tunnels keep working. The page then says *Weak connection, video reduced*, or *Video paused*. The video comes back by itself.

If the video breaks off, the page tries to start it again for up to 5 minutes. You do not need to press anything.

## Telemetry

Below the controls are the battery, the signal, the speed and the altitude, as far as the phone knows them. A value that needs attention turns red, for example a battery at 20% or less. *Old values* means that nothing new has arrived for some seconds.

The buttons beside them open more. Press the same button again to close it.

| Button | Contents |
|---|---|
| Settings | [Video and recording](video-settings.md) |
| Recording | Only with several cameras: [each camera's recording](recording.md#several-cameras) |
| Network | Which TURN servers the video may use |
| Details | All telemetry, the running video, and the model, memory and storage of the phone |
| Tunnels | The serial devices of the phone |
| Log | What happened, newest first |
| Map | Where the phone is, and [a warning when it goes away](#warn-when-the-phone-leaves-an-area) |

## Warn when the phone leaves an area

Press **Map** and choose a distance under *Warn when it leaves this area*. The area is a circle around the place where the phone is at that moment. When the phone leaves it, the page says so and how far it is outside. The area is kept in this browser, and watched only while the page of the phone is open.

## See where the phone was

Admins find the way of a phone under **Admin > Phones > Logs**, in *Map history*. **Save as GPX** saves the way of the chosen days as a file that other map apps can open.

## Open a serial tunnel

1. Press **Tunnels**. Every serial device that is set up on the phone is listed.
2. Press **Open** and wait until it says *Open*. *Retrying* means that the phone cannot reach the device and keeps trying.
3. Leave **Path** on *Automatic*, or [choose how the data travels](../../server/documentation/serial-tunnel.md#path-between-phone-and-server).
4. Copy the **Control address** or the **Listen-only address** into your program.

Treat these addresses like passwords. [Serial tunnel](../../server/documentation/serial-tunnel.md) says how they work.

## If something does not work

| What you see | What to do |
|---|---|
| A button is grey | Hold the mouse over it. It says why |
| "No UDP path to the phone" | Follow the reason in the message. Often another network helps, or an admin adds a [TURN server](../../server/documentation/turn-servers.md) |
| "The app is missing an Android permission" | Open the app on the phone and allow what is listed under *Needs attention* |
| No serial device under Tunnels | [Add it on the phone](../../android/documentation/serial-devices.md) |
| No rooms under Phones | An admin must give your account a room |
| *Unplugged* on a camera | Check its cable and the hub. It keeps its place and comes back by itself |
| *Phone hot or too slow, video reduced* | The phone sends fewer pictures of the small places first. Show fewer cameras, or let the phone cool down |
| No **Slide** and **Grid** | The phone has only one camera or runs only one at a time (then change it with the arrows), its app cannot do this, or the mode is *H.264, high frame rate*, which works with one camera only |
| "Reload to update" | The ground station was updated. Press it when you can do without the video for a moment |
