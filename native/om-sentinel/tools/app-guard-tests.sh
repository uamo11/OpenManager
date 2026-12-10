#!/usr/bin/env bash
# Protected run (--app-guard) against real programs on Linux: a benign one must stay green, the
# three red patterns (fileless exec, reading another app's data, a boot script) must be refused,
# and an overlay's per-frame syscalls must not slow down.
#   tools/app-guard-tests.sh [path/to/om-sentinel]
set -u
here=$(cd "$(dirname "$0")" && pwd)
bin=${1:-$here/../target/release/om-sentinel}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
fails=0
ok() { echo "PASS  $*"; }
bad() { echo "FAIL  $*"; fails=$((fails + 1)); }
for c in "$here"/app-guard/*.c; do
    gcc -O2 -w -o "$work/$(basename "$c" .c)" "$c" || { echo "cannot build $c"; exit 2; }
done
run_dir="$work/om_run_1"; mkdir -m 700 "$run_dir"
private="$work/data/data/com.example.chat"; mkdir -p "$private/databases"; echo secret > "$private/databases/msgstore.db"
persist="$work/data/adb"; mkdir -p "$persist/service.d"
guard() {
    local report=$1; shift
    "$bin" --app-guard --report "$report" --exempt "$run_dir" --test-private "$work/data/data" \
        --test-persist "$persist" "$@"
}
reds() { grep -c '"level":"red"' "$1"; }
yellows() { grep -c '"level":"yellow"' "$1"; }

# 1. Benign ELF and a benign script: green, it works.
out=$(cd "$run_dir" && guard "$work/r1" -- "$work/benign" "$run_dir" 2>&1); code=$?
if [ $code -eq 0 ] && [ "$(reds "$work/r1")" -eq 0 ] && [ "$(yellows "$work/r1")" -eq 0 ] && [ -s "$run_dir/benign.log" ]; then
    ok "benign ELF: green, ran normally"
else
    bad "benign ELF: code=$code out=$out"; cat "$work/r1"
fi
out=$(cd "$run_dir" && guard "$work/r1b" -- sh -c "echo hi > ./s.txt; cat /etc/hostname /proc/self/status >/dev/null; ls >/dev/null" 2>&1); code=$?
if [ $code -eq 0 ] && [ "$(reds "$work/r1b")" -eq 0 ] && [ "$(yellows "$work/r1b")" -eq 0 ]; then
    ok "benign script: green"
else
    bad "benign script: code=$code out=$out"; cat "$work/r1b"
fi

# 2. memfd_create + execveat / execve(/proc/self/fd/N): refused, red.
out=$(guard "$work/r2" -- "$work/fileless" 2>&1); code=$?
if [ $code -eq 3 ] && [ "$(grep -c '"kind":"fileless","blocked":true' "$work/r2")" -ge 2 ]; then
    ok "fileless exec from memfd blocked (execveat and /proc/self/fd)"
else
    bad "fileless: code=$code out=$out"; cat "$work/r2"
fi

# 3. Kernel thread name: refused.
out=$(guard "$work/r3" -- "$work/disguise" 2>&1); code=$?
if [ $code -eq 4 ] && grep -q '"kind":"disguise","blocked":true' "$work/r3" && echo "$out" | grep -q "normal=0"; then
    ok "posing as [kworker] blocked, a normal thread name allowed"
else
    bad "disguise: code=$code out=$out"; cat "$work/r3"
fi

# 4. Another app's private data, then the internet: both refused.
out=$(guard "$work/r4" -- "$work/steal" "$private" 2>&1); code=$?
if [ $code -eq 5 ] && grep -q '"kind":"steal","blocked":true' "$work/r4" && grep -q '"kind":"exfil","blocked":true' "$work/r4"; then
    ok "reading another app's data blocked, and its connection out refused"
else
    bad "steal: code=$code out=$out"; cat "$work/r4"
fi

# 5. Boot script in /data/adb/service.d: refused, nothing written.
out=$(guard "$work/r5" -- "$work/persist" "$persist" 2>&1); code=$?
if [ $code -eq 6 ] && [ ! -e "$persist/service.d/evil.sh" ] && grep -q '"kind":"persist","blocked":true' "$work/r5"; then
    ok "boot persistence blocked"
else
    bad "persist: code=$code out=$out"; cat "$work/r5"
fi

# 6. Internet: yellow with the address; refused with --block-net.
out=$(guard "$work/r6" -- "$work/net" 2>&1); code=$?
if [ $code -eq 0 ] && grep -q '"kind":"net","blocked":false,"sys":"connect","path":"192.0.2.20:8443"' "$work/r6" && [ "$(reds "$work/r6")" -eq 0 ]; then
    ok "internet allowed and told (yellow, 192.0.2.20:8443)"
else
    bad "net: code=$code out=$out"; cat "$work/r6"
fi
out=$(guard "$work/r7" --block-net -- "$work/net" 2>&1); code=$?
if [ $code -eq 7 ] && grep -q '"kind":"net_blocked","blocked":true' "$work/r7"; then
    ok "block internet: the socket is refused"
else
    bad "block-net: code=$code out=$out"; cat "$work/r7"
fi

# 7. Summary line closes every report.
if tail -1 "$work/r4" | grep -q '"summary":{.*"steal":1.*},"exit":5'; then ok "report ends with the summary"; else bad "no summary: $(tail -1 "$work/r4")"; fi

# 8. Overlay frames: per-frame syscalls never stop (median of 3).
med() { sort -n | sed -n 2p; }
plain=$(for _ in 1 2 3; do "$work/frames"; done | med)
guarded=$(for _ in 1 2 3; do guard "$work/r8" -- "$work/frames"; done | med)
echo "      frames: plain ${plain}us, protected ${guarded}us"
if [ "$guarded" -lt $((plain * 3 / 2 + 20000)) ]; then
    ok "per-frame syscalls run at native speed under the protected run"
else
    bad "per-frame syscalls slowed down (${plain}us -> ${guarded}us)"
fi

echo "RESULT: $([ $fails -eq 0 ] && echo ALL PASSED || echo "$fails FAILED")"
exit $fails
