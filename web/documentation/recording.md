# Record on the phone

Press **Record** on the page of a phone, and **Stop recording** to end it. The video need not be running.

The recording is made and saved on the phone. It goes on when the network fails, when you stop the video, and when you close the page. While it runs, everyone who opens the phone sees *Recording* and its duration.

## Settings

A phone with several cameras has a [tab of its own](#several-cameras) for this. On other phones, under **Settings**, *Recording on the phone*:

- **Same size and bitrate as the video** is on. Turn it off to record in another size, for example large on the phone while the video stays small.
- **Record sound** is off until you turn it on.

They cannot change while the phone records. The recording always uses the camera of the video, so the camera cannot change either.

At a **high frame rate** the phone can stream or record, not both. Starting one stops the other.

## Several cameras

If the phone uses [several cameras](watch.md#several-cameras) at once, each camera records into its own file, whether or not it is in the picture. **Record all** below the video starts all of them, and **Stop recording** ends all of them. The page says for example *Recording 3 of 4*.

Press **Recording** for each camera alone:

| It says | Meaning |
|---|---|
| Off | This camera does not record |
| Recording | It records, with the size and the duration |
| Waiting for camera | It was unplugged while it recorded. Its file is saved, and a new one starts when it is back |
| Failed | The reason is below it |
| Unplugged | It is not connected |

- **Record all** and **Stop all** are on top, with the free storage of the phone.
- A phone can record only so many cameras at once. If you have more, the button says for example *Record 2 of 4*, and the text below it names the ones that would start. The cameras in the picture go first. To choose others, press **Record** beside them.
- A phone that runs one camera at a time records the one in the picture. The others cannot be shown until the recording ends.
- Each camera records in its largest size up to 1920x1080 at 30 frames per second. Under **Advanced** you can choose another size, rate and bitrate, and which file gets the sound. A higher bitrate looks better and makes larger files. *Automatic* follows the size and rate, about 12 Mbps at 1920x1080 and 30 frames per second. These cannot change while the camera records. The sound counts for recordings that start later, and only one recording at a time can have it.
- Changing the picture, stopping the video or a weak network never changes a recording.

## Find the files

They are MP4 files in the `videos` folder, inside the folder that was chosen in the app. Each recording has a folder with the time of its start. Each file in it has its own start and the camera:

```
videos/
└── 2026-12-24_15-30-00/
    ├── 15-30-00_Back.mp4
    ├── 15-30-00_USB.mp4
    └── 15-32-10_USB.mp4
```

Here the USB camera was unplugged and came back at 15:32. A camera that you start while others record goes into the same folder. A long recording has several files, ending in `_part2`, `_part3` and so on.

Recordings from version 3.0.0 stay where they are, directly in `videos`.

Copy them from the phone, or let an admin download them under [Data](../../server/documentation/shell-and-files.md#files-messages-calls-notifications-and-contacts).

## If it fails

The page shows *Recording failed* and the reason. If the folder is not available, choose it again in the settings of the app. **Details** shows how much storage is free.
