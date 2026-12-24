#!/usr/bin/env bash
# Checks the service of an installed .deb. Needs root, systemd and a free port 8080. It turns the service on and off.
set -u
fail() { echo "FAILED: $1"; systemctl --no-pager status ussoi; exit 1; }
answers() {
    for _ in $(seq 40); do curl -fs http://localhost:8080/healthz && return; sleep 0.5; done
    fail "no answer from the service"
}

systemctl is-enabled --quiet ussoi && fail "the service is on before anybody turned it on"
systemctl enable --now ussoi || fail "cannot turn it on"
answers

file=/var/lib/ussoi/first-password.txt
[ "$(stat -c '%a %U' $file)" = "600 ussoi" ] || fail "the first password is not in a private file"
password=$(sed -n 's/^Password: //p' $file)
[ -n "$password" ] || fail "the file has no password"
journalctl -u ussoi --no-pager | grep -qF -- "$password" && fail "the first password is in the system log"

old=$(systemctl show -p MainPID --value ussoi)
systemctl kill -s KILL ussoi
sleep 6
answers
[ "$(systemctl show -p MainPID --value ussoi)" != "$old" ] || fail "it did not start again after a crash"

systemctl disable --now ussoi || fail "cannot turn it off"
systemctl is-failed --quiet ussoi && fail "a normal stop counts as a failure"
echo "OK"
