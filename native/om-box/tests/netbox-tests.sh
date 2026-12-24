#!/bin/sh
# Tries to break om-netbox from inside. Only in CI and with limits: see netbox_probe.py.
set -eu
[ "${CI:-}" = true ] || { echo "netbox-tests.sh: only runs in CI" >&2; exit 1; }
HERE=$(cd "$(dirname "$0")/.." && pwd)
cd "$HERE"
cargo build --release --locked
BOX=$HERE/target/release/om-box
T=$(mktemp -d)
echo keep > "$T/file"
python3 -c 'import socket,threading
s = socket.socket(); s.setsockopt(1, 2, 1); s.bind(("127.0.0.1", 18080)); s.listen(8); s.settimeout(60)
try:
    while True: s.accept()[0].close()
except OSError: pass' &
SERVER=$!
trap 'kill $SERVER 2>/dev/null; rm -rf "$T"' EXIT
sleep 1
echo "$T" | prlimit --nproc=2000 --cpu=30 timeout -k 5 60 "$BOX" om-netbox "$(command -v python3)" -B "$HERE/tests/netbox_probe.py"
[ "$(cat "$T/file")" = keep ] && [ "$(ls "$T")" = file ]
echo "--- the variables of the app do not go in"
[ -z "$(SECRET=1 "$BOX" om-netbox /usr/bin/env)" ]
echo "ALL HELD"
