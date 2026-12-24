# Choose a setup

| | LAN | VPS | Cloudflare tunnel |
|---|---|---|---|
| Works without internet | yes | no | no |
| Open ports needed | no | yes | no |
| Video works | always | nearly always, with TURN | if both networks allow direct UDP |

## LAN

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

## VPS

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

4. Start it. The account that runs it must be allowed to read the certificate and to use ports below 1024. The [service of the `.deb`](start.md#always-on-on-a-linux-server-or-virtual-machine) may use these ports; its user is `ussoi`, which you must allow to read the certificate. With a systemd unit of your own, a dedicated user gets that right from `AmbientCapabilities=CAP_NET_BIND_SERVICE`.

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

## Cloudflare tunnel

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
