# Start the ground station

You need Java 21. Building the web interface is not necessary: a built copy is in `web/dist`.

```bash
cd server
./gradlew installDist
./build/install/ussoi/bin/ussoi
```

Open <http://localhost:8080>.

**First login:** the first start prints a password for the user `admin`, once. Log in and change it under **Admin > Users**. If you lose it before you have a second admin, stop the server and delete the `data` folder; everything starts empty again.

Then:

1. As an admin, **add a room** on the home page with an ID and a password of at least 8 characters.
2. In the phone app, pick this server from the list, or type its address if it is not there. Enter the room ID and the room password, and press **Start**. The phone appears in the room.
3. Under **Admin > Users**, add accounts for other people:

| Role | May |
|---|---|
| viewer | See phones, telemetry and events. No video |
| operator | Also stream, record and open tunnels |
| admin | Also manage rooms, users, devices and TURN servers, choose which rooms each user may enter, take over a stream, open a shell on a phone, and see its files |

One operator at a time can stream from a phone.
