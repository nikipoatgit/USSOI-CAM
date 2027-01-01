---
name: record-video
description: Record video on a phone, with the right camera, light and zoom, and make sure that it really runs.
---

# Record video

1. Call `get_status`. The phone must be online and the camera connected. Choose the camera that the user means; if it is not clear, take the back one and say so.
2. Call `get_device` and check that storage is free. A minute needs roughly 100 MB.
3. Call `start_recording`, with several `camera_ids` or another size only if the user wants that; `get_cameras` says what is possible. Wait a few seconds, and call `get_status`. Only say that it records when `recording` of that camera is `on`. If it is `failed`, give the reason.
4. Use `set_camera` for light or zoom while it runs.
5. If the user gave a length, call `stop_recording` after it. Otherwise say clearly that it goes on until someone stops it.
6. After stopping, check with `get_status` that it is `off`.

The file stays on the phone. You cannot see or send the video. An admin can download it in the web page of the server.
