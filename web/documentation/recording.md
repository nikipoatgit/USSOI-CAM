# Record on the phone

Press **Record** on the page of a phone, and **Stop recording** to end it. The video need not be running.

The recording is made and saved on the phone. It goes on when the network fails, when you stop the video, and when you close the page. While it runs, everyone who opens the phone sees *Recording* and its duration.

## Settings

Under **Settings**, *Recording on the phone*:

- **Same size and bitrate as the video** is on. Turn it off to record in another size, for example large on the phone while the video stays small.
- **Record sound** is off until you turn it on.

They cannot change while the phone records. The recording always uses the camera of the video, so the camera cannot change either.

At a **high frame rate** the phone can stream or record, not both. Starting one stops the other.

## Find the files

They are MP4 files in the `videos` folder, inside the folder that was chosen in the app. The name says the mode, the time and the video:

```
WebRTC_20261224_153000_1280x720_30fps.mp4
```

A long recording has several files, ending in `_part2`, `_part3` and so on.

Copy them from the phone, or let an admin download them under [Files](../../server/documentation/shell-and-files.md#files).

## If it fails

The page shows *Recording failed* and the reason. If the folder is not available, choose it again in the settings of the app. **Details** shows how much storage is free.
