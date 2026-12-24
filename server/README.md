# USSOI ground station

Phones connect to this server, and you watch and control them from a browser. It carries the controls, the telemetry and serial data. Video goes straight from the phone to the browser over UDP and never through this server.

You need Java 21. Building the web interface is not necessary: a built copy is in `../web/dist`.

## Start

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

## Settings

Copy `server.properties.example` to `server.properties` in the folder you start the server from, or name another file with `--config=path`. Every key is optional. An environment variable overrides a key: `http.port` becomes `USSOI_HTTP_PORT`. The server refuses to start if a key is unknown or wrong, and says which.

| Key | Default | Meaning |
|---|---|---|
| `http.port`, `http.bind` | `8080`, `0.0.0.0` | Where plain HTTP listens. `http.bind` also applies to HTTPS |
| `tls.enabled`, `tls.port` | `false`, `8443` | HTTPS in this server |
| `tls.cert`, `tls.key` | | PEM files, read only at start |
| `tls.redirectHttp` | `false` | Send HTTP visitors to HTTPS |
| `trustProxy` | `false` | Which proxy on this machine to believe: `cloudflare` or `forwarded`, see below |
| `ice.stun` | Google and Cloudflare | STUN servers, comma separated. Empty for none |
| `ice.turn.urls`, `ice.turn.secret` | | Your TURN server and its shared secret. Admins can also add TURN servers in the web UI, under **Admin > Settings** |
| `web.root`, `data.dir` | `../web/dist`, `data` | Web interface, and the database. Everything in `web.root` is public, so the server refuses to start if `data.dir`, the TLS key or the config file is inside it |
| `lan.announce`, `lan.name` | `true`, the computer's name | Let phones on the same network find this server, and the name they show |
| `log.level` | `INFO` | `DEBUG` shows more. The log goes to the console |

Relative paths start at the folder you run the server from.

## Which setup?

| | LAN | VPS | Cloudflare tunnel |
|---|---|---|---|
| Works without internet | yes | no | no |
| Open ports needed | no | yes | no |
| Video works | always | nearly always, with TURN | if both networks allow direct UDP |

### LAN

The defaults are enough. The server announces itself, so phones on the same network, or on a hotspot of this computer, list it by name. At the start it also prints its addresses on the network, for browsers and for typing into a phone. Allow TCP port 8080 and UDP port 5353 (for the announcement) in the firewall of the server. Plain HTTP is not encrypted, so use it only on a network you trust.

Browsers allow the *H.264 over UDP* mode only over HTTPS or on `localhost`. To use it from another computer, make a certificate:

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 825 -keyout key.pem -out cert.pem \
  -subj "/CN=ussoi" -addext "subjectAltName=IP:192.168.1.10"
```

```properties
tls.enabled=true
tls.cert=cert.pem
tls.key=key.pem
```

Open `https://<server ip>:8443` and accept the browser's warning. The phone does not trust this certificate and stays on `http://<server ip>:8080`, so leave `tls.redirectHttp` off.

### VPS

You need a domain that points to the VPS, for example `gs.example.com`, and these open ports: TCP 80 and 443, UDP 3478 and UDP 49152-65535.

1. Get a certificate. Port 80 must be free while this runs:

   ```bash
   sudo certbot certonly --standalone -d gs.example.com
   ```

2. Install [coturn](https://github.com/coturn/coturn), which relays video when phone and browser cannot reach each other directly. Make a secret with `openssl rand -hex 32` and put this in `/etc/turnserver.conf`:

   ```
   listening-port=3478
   realm=gs.example.com
   use-auth-secret
   static-auth-secret=<the secret>
   min-port=49152
   max-port=65535
   no-cli
   no-tcp-relay
   denied-peer-ip=10.0.0.0-10.255.255.255
   denied-peer-ip=172.16.0.0-172.31.255.255
   denied-peer-ip=192.168.0.0-192.168.255.255
   denied-peer-ip=127.0.0.0-127.255.255.255
   ```

   If the VPS has a private address behind its public one, add `external-ip=<public>/<private>`.

3. Write `server.properties`. Only you should be able to read it (`chmod 600`), because it holds the secret:

   ```properties
   http.port=80
   tls.enabled=true
   tls.port=443
   tls.cert=/etc/letsencrypt/live/gs.example.com/fullchain.pem
   tls.key=/etc/letsencrypt/live/gs.example.com/privkey.pem
   tls.redirectHttp=true
   ice.turn.urls=turn:gs.example.com:3478?transport=udp
   ice.turn.secret=<the secret>
   ```

4. Start it. The account that runs it must be allowed to read the certificate and to use ports below 1024. With systemd, a dedicated user gets the second right from `AmbientCapabilities=CAP_NET_BIND_SERVICE`.

The phone uses `https://gs.example.com`. Restart the server after each certificate renewal.

A web proxy on the same VPS also works instead of TLS in this server. Set `http.bind=127.0.0.1` and `trustProxy=forwarded`. The proxy must pass on `Host` and WebSocket upgrades, set `X-Forwarded-Proto`, and add the visitor's address to the end of `X-Forwarded-For`; without that address all visitors share one login limit. Caddy does all this by itself. For nginx:

```nginx
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Host $http_host;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $http_connection;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
}
```

### Cloudflare tunnel

This needs no open port. Run the server and `cloudflared` on the same machine:

```properties
http.bind=127.0.0.1
trustProxy=cloudflare
```

Point the tunnel at `http://localhost:8080`. For a first test without a domain:

```bash
cloudflared tunnel --url http://localhost:8080
```

Phone and browser use the `https://` address that Cloudflare gives you. The tunnel carries no video. If one of the networks blocks direct UDP, which is common for mobile networks, there is no video, unless you add a TURN server that is reachable from the internet, under Admin, Settings.

## STUN and TURN servers

Admins add them under **Admin > Settings**, each with a name. **Paste JSON** takes the whole answer of a provider at once, in the `iceServers` form of WebRTC or that of the TURN REST API. Many providers give out logins that expire; the server cannot renew those. STUN servers are always used, TURN servers can be chosen. Operators choose them by name under **Network** on the page of a phone, or leave it on All servers. With several, phone and browser find out which one works. They never see addresses or passwords in the page, but the browser and the phone of a stream get what they need to use the server.

- Prefer a shared secret to a user name with a fixed password, and make it long and random: `openssl rand -hex 32`. From a secret this server makes credentials that end after 12 hours. A fixed password stays valid for everyone who once got it.
- TURN credentials are always sent encrypted. But on plain HTTP somebody who listens can copy a login cookie or the token of a phone, and with it ask for credentials too. Use HTTPS outside a network you trust.
- Whoever can read the `data` folder can read the TURN passwords and secrets.
- Use coturn 4.16.0 or later. On a public server set `denied-peer-ip` for the private address ranges, as shown under VPS, so that nobody reaches your internal network through it. Do not set it for a range in which the TURN server itself must reach phones or browsers, on the same LAN or VPN.

## Serial tunnel

Press **Open** at a serial device on the page of the phone. Two addresses appear:

- **Control**: reads and writes. A second program that connects here replaces the first.
- **Listen**: only reads, any number of programs.

Both are WebSocket addresses that carry the raw serial bytes, so the ground control program needs WebSocket support or a small bridge. Whoever knows the address can use it: treat it like a password. Every user has their own addresses. They stay the same until the phone or the user is removed, or the user gets a new password; programs that use them are then disconnected.

## Remote shell

Under **Admin > Phones**, **Shell** opens a terminal on a phone that is online. The user of the phone must first turn on *Allow remote shell* in the app's settings. You type your own password each time. The commands run with the rights of the app, and everything ends when you close the page.

What you type is stored in the command log of the phone, the output is not. So do not type passwords there. Without HTTPS others on the network could read along.

## Files

Under **Admin > Phones**, **Files** shows the files of a phone, and downloads files and folders. Nothing on the phone can be changed. The user of the phone must first turn on **Files** in the app's settings. You type your own password once each time you open it.

A folder arrives as a ZIP file. Files that could not be read are listed in `not-included.txt` inside it. A download that breaks off is shown as failed by the browser; start it again.

The folder lists you look at are saved on this server, so you can read them again while the phone is offline. Downloaded files are not kept here. Saved lists stay until you press **Delete saved data** or remove the phone. They are not encrypted in the `data` folder, so protect that folder and its backups.

The command log of the phone keeps who looked at the files and which were downloaded, not what was in them. Without HTTPS others on the network could read along.

## If something does not work

| What you see | What to do |
|---|---|
| "cannot listen on ..." | Another program uses the port, or it is below 1024 |
| "The web UI is not built" | Start the server from `server/`, or set `web.root` |
| The phone does not list the server | Both must be on the same network, and UDP port 5353 must be open. Guest Wi-Fi often keeps devices apart. Typing the address works without the list. With `tls.redirectHttp=true`, `http.bind=127.0.0.1` or `lan.announce=false` nothing is announced |
| Phone online, "No UDP path" | The message names the likely cause. A TURN server usually helps. Add it under Admin, Settings |
| H.264 mode greyed out | Open the page over HTTPS, in a current Chrome or Edge |
| "Too many attempts" | Wait 5 minutes |
| "This phone belongs to another room" | To move a phone, an admin first removes it under **Admin > Phones**, then it connects with the new room |

## Backup and update

Stop the server and copy the `data` folder. It holds the accounts, rooms, tunnel addresses and TURN passwords, so keep the copy private. A database of version 2 is not taken over: it is renamed to `users.db.v2-backup`, and you start with an empty one.

**Update the server first, then the phones.** A newer server also works with apps that are a little older; if not, the phone says which side to update and connects by itself afterwards. Pages that were open during the update show *Reload to update*.

If a new version changes the database, the server first copies it to `data/ussoi-schema-N.db`. To go back to the version before, stop the server, delete `ussoi.db`, `ussoi.db-wal` and `ussoi.db-shm`, rename the copy to `ussoi.db` and start the old server. What was saved after the update is then lost. The copy is as private as the database, and is deleted after 30 days.

For developers: [CLAUDE.md](CLAUDE.md) and [../proto/README.md](../proto/README.md).
