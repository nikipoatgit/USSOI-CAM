---
name: show-video
description: Start, change or stop the live video of a phone in the browser page that the user has open.
---

# Show the live video

1. Call `get_status`. The phone must be online. Look at `cameras` for the names, such as Back and Front, and at `live_video`.
2. Call `start_video` with the `camera_ids` that the user wants. Leave out the rest, so that the page keeps what the user chose there.
3. If it says that no page is open, ask the user to open the phone in the web page of the server, and try again after that. The video appears there, not here: you cannot see it. To see something yourself use `take_photo`, if you have it.
4. Change running video with `change_video`: another camera, several in one picture, pause, turn it, the bitrate or the microphone. Use `set_camera` for light and zoom.
5. For another size, frame rate, mode or sound call `stop_video`, then `start_video`.
6. Say what the tool answered, not what you asked for. The phone may not have exactly the size that you wanted.

If somebody else watches, do not try again and again: only that person can stop it, or an admin in the web page.
