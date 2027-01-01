# Settings

Settings are in the file `server.properties`, see [Where the files are](#where-the-files-are). [`server.properties.example`](https://github.com/nikipoatgit/USSOI-CAM/blob/main/server/server.properties.example) shows every key. `--config=path` names another file. Every key is optional. An environment variable overrides a key: `http.port` becomes `USSOI_HTTP_PORT`. The server refuses to start if a key is unknown or wrong, and says which.

| Key | Default | Meaning |
|---|---|---|
| `http.port`, `http.bind` | `8080`, `0.0.0.0` | Where plain HTTP listens. `http.bind` also applies to HTTPS |
| `tls.enabled`, `tls.port` | `false`, `8443` | HTTPS in this server |
| `tls.cert`, `tls.key` | | PEM files, read only at start |
| `tls.redirectHttp` | `false` | Send HTTP visitors to HTTPS |
| `trustProxy` | `false` | Which proxy on this machine to believe: `cloudflare` or `forwarded`, see [Choose a setup](hosting.md) |
| `ice.stun` | Google and Cloudflare | STUN servers, comma separated. Empty for none |
| `ice.turn.urls`, `ice.turn.secret` | | Your TURN server and its shared secret. Admins can also add TURN servers in the web UI, under **Admin > Settings** |
| `web.root`, `data.dir` | `../web/dist` or the installed one, `data` | Web interface, and the database. Everything in `web.root` is public, so the server refuses to start if `data.dir`, the TLS key or the config file is inside it |
| `lan.announce`, `lan.name` | `true`, the computer's name | Let phones on the same network find this server, and the name they show |
| `log.level` | `INFO` | `DEBUG` shows more. The log goes to the console |
| `login.twoStepOff` | | A user whose [two-step login](start.md#two-step-login) is switched off at the start. Remove it after that |

## Where the files are

`server.properties` and the `data` folder are here, and relative paths start here. An installed server prints where its data is when it starts. An update or removal of the program leaves it alone.

| Started from | Folder |
|---|---|
| Installer, Linux | `~/.local/share/ussoi` |
| Installer, Linux service | `/var/lib/ussoi` |
| Installer, Windows | `%LOCALAPPDATA%\USSOI` |
| Installer, macOS | `~/Library/Application Support/USSOI` |
| Source | The folder you run the server from |
