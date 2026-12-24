#!/usr/bin/env bash
# Starts an installed ground station and checks that it answers, serves the web UI and shows the first password.
# Usage: packaging/smoke-test.sh <program>    (needs a user without data of an earlier start, and a free port 18080)
set -u
log=$(mktemp)
USSOI_HTTP_PORT=18080 USSOI_LAN_ANNOUNCE=false TERM=xterm "$1" > "$log" 2>&1 &
pid=$!
trap 'kill $pid 2>/dev/null; wait $pid 2>/dev/null' EXIT

fail() { echo "FAILED: $1"; sed 's/password "[^"]*"/password (hidden)/' "$log"; exit 1; }

for _ in $(seq 60); do
    curl -fs http://localhost:18080/healthz > /dev/null 2>&1 && break
    kill -0 $pid 2>/dev/null || fail "the program ended"
    sleep 0.5
done
curl -fs http://localhost:18080/healthz || fail "no answer from /healthz"
page=$(curl -fs http://localhost:18080/) || fail "no web UI"
script=$(grep -o 'assets/index-[^"]*\.js' <<< "$page" | head -1)
[ -n "$script" ] || fail "the page has no script"
curl -fs -o /dev/null "http://localhost:18080/$script" || fail "cannot load $script"
grep -q 'First start. Log in with user "admin"' "$log" || fail "no first password"
grep 'The data is in' "$log" || fail "not started as an installed program"
echo "OK"
