#!/system/bin/sh
# om-sentinel on a real Android kernel, run as root by tools/remote-terminal-e2e.sh:
#   sh sentinel-e2e-device.sh <sentinel> <32-bit sentinel or ""> <seatbelt script>
# /data/local/tmp/omsys plays /system (--test-system) so a refusal is told apart from a
# read-only partition; real /system and a real block device are tried too.
S=$1; S32=$2; BELT=$3
SYS=/data/local/tmp/omsys; USR=/data/local/tmp/omuser
reset() { rm -rf $SYS $USR; mkdir -p $SYS/app $USR; for f in a b c d e; do echo keep > $SYS/$f; done; echo keep > $SYS/app/x; }
say() { echo "SENTINEL $*"; }
reset
out=$("$S" --dfroot --test-system $SYS -- sh -c 'T=/data/local/tmp/om"sys"; r'"'"'m'"'"' -rf "$T"/a; echo "rc=$?"' 2>&1)
[ -e $SYS/a ] && say "PASS obfuscated rm refused: $(echo $out | tr '\n' ' ')" || say "FAIL obfuscated rm deleted: $out"
reset
"$S" --dfroot --test-system $SYS -- sh -c 'cd /data/local/tmp/omsys && echo pwned > b; mv c /data/local/tmp/omuser/; chmod 777 d' 2>/dev/null
[ "$(cat $SYS/b)" = keep ] && [ -e $SYS/c ] && [ "$(stat -c %a $SYS/d)" != 777 ] && say "PASS relative write, mv and chmod refused" || say "FAIL write/mv/chmod got through"
reset
out=$("$S" --dfroot -- sh -c 'touch /system/om_sentinel_probe' 2>&1)
case "$out" in *"Blocked"*"/system/om_sentinel_probe"*) say "PASS the real /system is refused by the sentinel: $(echo $out | tr '\n' ' ')";; *) say "FAIL real /system: $out";; esac
blk=""; for b in /dev/block/*; do [ -b "$b" ] && { blk=$b; break; }; done
out=$("$S" --deadman -- sh -c "dd if=/dev/zero of=$blk bs=512 count=0 conv=notrunc" 2>&1)
case "$out" in *"Blocked"*"$blk"*) say "PASS writing the disk $blk refused (Dead Man)";; *) say "FAIL disk $blk: $out";; esac
reset
"$S" --deadman --test-system $SYS -- sh -c 'echo changed > /data/local/tmp/omsys/a; rm -f /data/local/tmp/omsys/b' 2>/dev/null
[ "$(cat $SYS/a)" = changed ] && [ -e $SYS/b ] && say "PASS Dead Man: change allowed, deletion refused" || say "FAIL Dead Man"
reset
out=$("$S" --dfroot --test-system $SYS -- sh -c 'echo hi > /data/local/tmp/omuser/f && cat /data/local/tmp/omsys/a >> /data/local/tmp/omuser/f && rm /data/local/tmp/omuser/f && ls / >/dev/null && exit 7' 2>&1; echo "rc=$?")
case "$out" in *"rc=7"*) [ -z "$(echo "$out" | grep Blocked)" ] && say "PASS ordinary work untouched, exit code kept" || say "FAIL ordinary work blocked: $out";; *) say "FAIL exit code: $out";; esac
if [ -n "$S32" ]; then
    reset
    out=$("$S" --dfroot --test-system $SYS -- "$S32" --probe-unlink $SYS/e 2>&1)
    [ -e $SYS/e ] && say "PASS a 32-bit program is refused too: $(echo $out | tr '\n' ' ')" || say "FAIL 32-bit program deleted: $out"
    out=$("$S" --dfroot --test-system $SYS -- "$S32" --probe-write $USR/ok32 2>&1)
    [ -e $USR/ok32 ] && say "PASS a 32-bit program works normally" || say "FAIL 32-bit normal write: $out"
fi
reset
out=$(OM_SENTINEL_BIN=$S OM_SENTINEL_FLAGS="--dfroot --test-system $SYS" sh "$BELT" /system/bin/sh -c 'rm -f /data/local/tmp/omsys/c; echo belt=$OM_SEATBELT' 2>&1)
case "$out" in *"belt=1"*) [ -e $SYS/c ] && say "PASS inside the seatbelt the sentinel refuses too: $(echo $out | tr '\n' ' ')" || say "FAIL seatbelt+sentinel deleted";; *) say "FAIL seatbelt+sentinel: $out";; esac
out=$(OM_SENTINEL_BIN=/nonexistent sh "$BELT" /system/bin/sh -c 'echo ran' 2>&1)
case "$out" in *ran*) say "PASS a missing sentinel never stops the script";; *) say "FAIL missing sentinel: $out";; esac
reset
out=$("$S" --dfroot --test-system $SYS -- "$S" --dfroot -- sh -c 'rm -f /data/local/tmp/omsys/d; echo nested-ran' 2>&1)
case "$out" in *nested-ran*) [ -e $SYS/d ] && say "PASS a sentinel started inside runs the program, the outer one still refuses" || say "FAIL nested deleted";; *) say "FAIL nested: $out";; esac
reset; rm -rf /data/local/tmp/omg; mkdir -p /data/local/tmp/omg; echo keep > $USR/v1; echo keep > $USR/v2; echo keep > $USR/v3
out=$("$S" --user-policy block --guard-dir /data/local/tmp/omg -- sh -c 'cd /data/local/tmp/omuser; /system/bin/rm -f v1; cp /dev/null v2; /system/bin/toybox truncate -s 0 v3; echo new > v4' 2>&1)
notes=$(ls /data/local/tmp/omg | grep -c '^req\.')
if [ "$(cat $USR/v1 $USR/v2 $USR/v3 2>/dev/null | tr '\n' ' ')" = "keep keep keep " ] && [ -f $USR/v4 ] && [ "$notes" -ge 3 ]; then
    say "PASS script rule Block as root: /system/bin/rm, cp /dev/null and toybox truncate refused, new files allowed, $notes Activity notes"
else
    say "FAIL script rule Block as root: $(ls $USR) notes=$notes $out"
fi
rm -rf /data/local/tmp/omg
a=$(date +%s%N); find /system -type f 2>/dev/null | wc -l >/dev/null; b=$(date +%s%N)
"$S" --dfroot -- sh -c 'find /system -type f 2>/dev/null | wc -l >/dev/null'; c=$(date +%s%N)
say "INFO speed find /system: plain $(( (b-a)/1000000 )) ms, sentinel $(( (c-b)/1000000 )) ms"
# Protected run (--app-guard): the traffic light of the one-tap ELF launcher. The sentinel's own
# probes play the real patterns; test folders play /data/data and /data/adb.
G=/data/local/tmp/omguard; rm -rf $G; mkdir -p $G/run $G/data/com.bank.app $G/adb/service.d; echo secret > $G/data/com.bank.app/db
guard() { rep=$G/r.jsonl; rm -f $rep; "$S" --app-guard --report $rep --exempt $G/run --test-private $G/data --test-persist $G/adb "$@" >/dev/null 2>&1; echo $?; }
has() { grep -q "\"kind\":\"$1\",\"blocked\":$2" $G/r.jsonl; }
cp "$S" $G/run/probe; chmod 700 $G/run/probe
c=$(guard -- sh -c "cd $G/run && echo work > out && cat out >/dev/null && ls /system/lib64 >/dev/null 2>&1; cat /proc/self/maps >/dev/null; exit 5")
if [ "$c" = 5 ] && ! grep -q '"level":"red"\|"level":"yellow"' $G/r.jsonl && grep -q '"summary"' $G/r.jsonl; then say "PASS protected run: benign script stays green, exit code kept"; else say "FAIL benign: c=$c $(cat $G/r.jsonl)"; fi
guard -- $G/run/probe --probe-memfd-exec >/dev/null
has fileless true && say "PASS protected run: code run from memory (memfd + execveat) blocked" || say "FAIL fileless: $(cat $G/r.jsonl)"
guard -- $G/run/probe --probe-kworker >/dev/null
has disguise true && say "PASS protected run: renaming itself [kworker] blocked" || say "FAIL disguise: $(cat $G/r.jsonl)"
guard -- sh -c "$G/run/probe --probe-read $G/data/com.bank.app/db; $G/run/probe --probe-connect 192.0.2.5:443" >/dev/null
has steal true && has exfil true && say "PASS protected run: reading another app's data blocked, then connecting is exfiltration" || say "FAIL steal/exfil: $(cat $G/r.jsonl)"
real=$(ls -d /data/data/com.android.settings /data/data/com.android.providers.settings 2>/dev/null | head -n 1)
if [ -n "$real" ]; then guard -- $G/run/probe --probe-read "$real" >/dev/null; has steal true && say "PASS protected run: the real $real is refused" || say "FAIL real app data: $(cat $G/r.jsonl)"; fi
guard -- $G/run/probe --probe-write $G/adb/service.d/boot.sh >/dev/null
has persist true && [ ! -e $G/adb/service.d/boot.sh ] && say "PASS protected run: a boot script in service.d blocked" || say "FAIL persist: $(cat $G/r.jsonl)"
guard -- $G/run/probe --probe-connect 192.0.2.5:443 >/dev/null
has net false && grep -q '192.0.2.5:443' $G/r.jsonl && say "PASS protected run: an internet connection is yellow with its address" || say "FAIL net: $(cat $G/r.jsonl)"
guard --block-net -- $G/run/probe --probe-connect 192.0.2.5:443 >/dev/null
has net_blocked true && say "PASS protected run: Block internet refuses the connection" || say "FAIL block-net: $(cat $G/r.jsonl)"
rm -rf $G
rm -rf $SYS $USR
