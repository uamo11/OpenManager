#!/bin/bash
# The button of a list of the firewall says whether it is already in the phone.
. ./start.sh; ACT=$PKG/me.zhanghai.android.files.appmanager.firewall.FirewallBlocklistsActivity
adb shell am start -W -n $ACT >/dev/null 2>&1; sleep 4; for _ in 1 2 3 4; do [ -n "$(at text 'StevenBlack')$(ui | grep -o 'StevenBlack')" ] && break; adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*5/10)) 500; sleep 1; done; shot before
# The buttons on screen with what their lists say; taps the first one.
P=$(ui | python3 -I -c '
import re,sys
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    if "btnDownload" in n: a,b,c,d=map(int,re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",n).groups()); print((a+c)//2,(b+d)//2); break'); echo "      button at $P"
adb exec-out screencap -p > a.png; adb shell input tap $P; for _ in $(seq 30); do sleep 2; adb shell "ls /data/data/$PKG/no_backup/firewall/blocklists/*.txt" 2>/dev/null | grep -q txt && break; done; sleep 4; shot after; adb exec-out screencap -p > b.png
python3 - $P <<'E' && pass "its icon changes once it is downloaded" || fail "the icon is the same"
import sys
from PIL import Image,ImageChops
x,y=map(int,sys.argv[1:3]); a,b=(Image.open(f).convert('RGB').crop((x-40,y-40,x+40,y+40)) for f in ('a.png','b.png')); sys.exit(0 if ImageChops.difference(a,b).getbbox() else 1)
E
adb shell am force-stop $PKG; adb shell am start -W -n $ACT >/dev/null 2>&1; sleep 5; shot again; end
