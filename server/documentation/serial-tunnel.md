# Serial tunnel

Press **Open** at a serial device on the page of the phone. Two addresses appear:

- **Control**: reads and writes. A second program that connects here replaces the first.
- **Listen**: only reads, any number of programs.

Both are WebSocket addresses that carry the raw serial bytes, so the ground control program needs WebSocket support or a small bridge. Whoever knows the address can use it: treat it like a password. Every user has their own addresses. They stay the same until the phone or the user is removed, or the user gets a new password; programs that use them are then disconnected.
