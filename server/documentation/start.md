# Start the ground station

## With an installer

Take the file for your computer from the [Releases page](https://github.com/nikipoatgit/USSOI-CAM/releases), from a release tagged `server-x.y.z`. Java and the web interface are inside.

| System | File | Install and start |
|---|---|---|
| Debian, Ubuntu | `.deb`, `x64` for Intel and AMD or `arm64` for ARM, such as a Raspberry Pi with a 64-bit system | `sudo apt install ./USSOI-server-*.deb`, then **USSOI ground station** in the menu, or `/opt/ussoi/bin/ussoi` |
| Windows | `.exe` | Open it, then start **USSOI** from the Start menu |
| macOS | `.dmg`, for Apple silicon or Intel | Drag **USSOI** to Applications and open it there |

The installers are not signed, so Windows and macOS warn the first time. On Windows choose **More info > Run anyway**. On macOS allow it under **System Settings > Privacy & Security**.

The server runs in a window with text. Closing the window stops it.

## Always on, on a Linux server or virtual machine

The `.deb` also has a service, which is off at first. It needs no screen, starts with the computer and starts again after a crash.

```bash
sudo systemctl enable --now ussoi
sudo cat /var/lib/ussoi/first-password.txt
```

The second line shows the password for the first login. Delete that file after you changed the password. The browser on another computer opens `http://<server ip>:8080`; for a server on the internet, first [choose a setup](hosting.md).

| To | Command |
|---|---|
| See if it runs | `systemctl status ussoi` |
| Read its messages | `journalctl -u ussoi` |
| Restart it, for example after changing the settings | `sudo systemctl restart ussoi` |
| Turn it off | `sudo systemctl disable --now ussoi` |

Settings go into `/var/lib/ussoi/server.properties`. The service has its own data, separate from a server that you start from the menu, and only one of them can use port 8080 at a time.

## From the source

You need Java 21. Building the web interface is not necessary: a built copy is in `web/dist`.

```bash
cd server
./gradlew installDist
./build/install/ussoi/bin/ussoi
```

## First login

Open <http://localhost:8080>.

The first start prints a password for the user `admin`, once. Log in and change it under **Admin > Users**. If you lose it before you have a second admin, stop the server and delete the [`data` folder](settings.md#where-the-files-are); everything starts empty again.

Then:

1. As an admin, **add a room** on the home page with an ID and a password of at least 8 characters.
2. In the phone app, pick this server from the list, or type its address if it is not there. Enter the room ID and the room password, and press **Start**. The phone appears in the room.
3. Under **Admin > Users**, add accounts for other people:

| Role | May |
|---|---|
| viewer | See phones, telemetry and events. No video |
| operator | Also stream, record and open tunnels |
| admin | Also manage rooms, users, devices and TURN servers, choose which rooms each user may enter, take over a stream, open a shell on a phone, and see its files, messages, calls, notifications and contacts |

One operator at a time can stream from a phone.

## Two-step login

An admin can protect the own login with a code from an authenticator app on a phone. Press **Two-step** beside your name under **Admin > Users**, scan the picture, and enter the code and your password. Your other logins end. From then on a login needs the password and a code.

Lost the phone? Another admin can switch it off in the same place. If you are the only admin, write `login.twoStepOff=admin` (your user ID) into `server.properties`, start the server again, log in, and remove the line.

## Who did what

**Admin > Activity** lists logins, also failed ones, changes by admins, and every command to a phone with its user, as long as logs are kept (14 days, see **Settings** there).
