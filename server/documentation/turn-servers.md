# STUN and TURN servers

Admins add them under **Admin > Settings**, each with a name. **Paste JSON** takes the whole answer of a provider at once, in the `iceServers` form of WebRTC or that of the TURN REST API. Many providers give out logins that expire; the server cannot renew those. STUN servers are always used, TURN servers can be chosen. Operators choose them by name under **Network** on the page of a phone, or leave it on All servers. With several, phone and browser find out which one works. They never see addresses or passwords in the page, but the browser and the phone of a stream get what they need to use the server.

- *TURN UDP/TCP* fits most servers: phone and browser try both and prefer UDP. TCP helps in networks that block UDP. Choose *TURN TLS* in addition if your server offers it, for networks that let only HTTPS through.
- Prefer a shared secret to a user name with a fixed password, and make it long and random: `openssl rand -hex 32`. From a secret this server makes credentials that end after 12 hours. A fixed password stays valid for everyone who once got it.
- TURN credentials are always sent encrypted. But on plain HTTP somebody who listens can copy a login cookie or the token of a phone, and with it ask for credentials too. Use HTTPS outside a network you trust.
- Whoever can read the `data` folder can read the TURN passwords and secrets.
- Use coturn 4.16.0 or later. On a public server set `denied-peer-ip` for the private address ranges, as shown under [VPS](hosting.md#vps), so that nobody reaches your internal network through it. Do not set it for a range in which the TURN server itself must reach phones or browsers, on the same LAN or VPN.
