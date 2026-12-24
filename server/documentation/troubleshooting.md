# Ground station problems

| What you see | What to do |
|---|---|
| "cannot listen on ..." | Another program uses the port, or it is below 1024 |
| "The web UI is not built" | Start the server from `server/`, or set `web.root` |
| The phone does not list the server | Both must be on the same network, and UDP port 5353 must be open. Guest Wi-Fi often keeps devices apart. Typing the address works without the list. With `tls.redirectHttp=true`, `http.bind=127.0.0.1` or `lan.announce=false` nothing is announced |
| Phone online, "No UDP path" | The message names the likely cause. A TURN server usually helps. Add it under Admin, Settings |
| H.264 mode greyed out | Open the page over HTTPS, in a current Chrome or Edge |
| "Too many attempts" | Wait 5 minutes |
| "This phone belongs to another room" | To move a phone, an admin first removes it under **Admin > Phones**, then it connects with the new room |
