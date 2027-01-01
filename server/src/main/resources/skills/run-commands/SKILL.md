---
name: run-commands
description: Run shell commands on an Android phone to examine a problem, with the few rights of the app.
---

# Run commands on a phone

1. Use another tool if one does the same: `get_status`, `get_device` and `list_files` are faster and safer.
2. The shell has the rights of an ordinary app, without root. `getprop`, `df -h`, `ip addr`, `ping -c 3`, `ps`, `cat /proc/meminfo`, `ls` and `logcat -d -t 200` (only of this app) usually work. `dumpsys`, `pm` and `settings` are mostly refused.
3. Begin with commands that only read. Each call is a new shell, so put `cd` and what follows into one command.
4. Before a command that changes or deletes something, show it to the user, say what it does, and wait for a yes.
5. Programs that do not end are stopped. Limit them, such as `ping -c 3` or `head -n 50`.
6. Say what the output means, and quote only the lines that matter.

"Permission denied" is the rule on Android, not a fault. Do not try to get around it. Never type passwords: commands are logged on the server.
