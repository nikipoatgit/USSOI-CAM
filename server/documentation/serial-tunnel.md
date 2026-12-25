# Serial tunnel

Press **Open** at a serial device on the page of the phone. Two addresses appear:

- **Control**: reads and writes. A second program that connects here replaces the first.
- **Listen**: only reads, any number of programs.

Both are WebSocket addresses that carry the raw serial bytes. A program without WebSocket support can use a [TCP or UDP port](#tcp-and-udp-port) instead. Whoever knows the address can use it: treat it like a password. Every user has their own addresses. They stay the same until the phone or the user is removed, or the user gets a new password; programs that use them are then disconnected.

## TCP and UDP port

An admin can open a plain port for each serial device, under **TCP and UDP port**:

| Choice | Who can connect |
|---|---|
| Off | Nobody. This is the default |
| This server only | Programs on the computer of the server, at `127.0.0.1` |
| Network | Everyone who can reach the server |

The server picks the number, the first free one from 5760, and shows it. TCP and UDP have the same number, which stays the same after a restart.

**A port asks for no password and is not encrypted.** Whoever reaches it controls the serial device. Use *Network* only on a network you trust, never on a server that is open to the internet, unless a firewall lets only your own computers in. From elsewhere, use an SSH tunnel to a port that is open to *This server only*: `ssh -L 5760:127.0.0.1:5760 you@server`. *Network* is refused if `http.bind` allows only the computer of the server.

- One program controls at a time, over the port or the control address. A new TCP program takes over when it sends its first bytes.
- With UDP the program must send first, because the server learns its address from that. It counts as gone after 60 s of silence. It does not take over from a program that is connected by TCP or WebSocket.
- UDP can lose data between program and server. Prefer TCP if the program offers both.

## Path between phone and server

**Path** chooses how the data travels between the phone and the server. The addresses for your program stay the same.

| Path | Use |
|---|---|
| Automatic | The default. Uses UDP while it works and changes to WebSocket while UDP is blocked. Nothing is lost by the change |
| WebSocket | Works wherever the phone is online |
| UDP | A direct way only, without a TURN server |
| UDP/TCP (TURN) | Through a [TURN server](turn-servers.md) only. The phone may reach it over TCP, if UDP is blocked |

UDP helps most when the server is behind a Cloudflare tunnel, because the data then need not go through Cloudflare. No port has to be opened for it. If a firewall on the server also blocks outgoing UDP, *Automatic* stays on WebSocket. On Linux, UDP needs OpenSSL 3 and zstd, which the `.deb` installs; without them the server says so when it starts.
