#!/bin/bash
# "Sort file menu" opens, a drag is kept, and the menu of a file follows it.
. ./start.sh; D=/sdcard/Menu; adb shell "mkdir -p $D; echo a > $D/one.txt"
order() { ui | python3 -I -c '
import re,sys
r=[]
for n in re.findall(r"<node [^>]*>", sys.stdin.read()):
    m=re.search(r"resource-id=\"[^\"]*/(btn(?:Copy|Move|Delete|Rename|Tools|Compress|Properties|Share|OpenWith|AddBookmark|PinFolder|Permissions|Compare))\"",n)
    if m: b=re.search(r"bounds=\"\[(\d+),(\d+)\]",n); r.append((int(b[2]),int(b[1]),m[1][3:]))
print(" ".join(x[2] for x in sorted(r)))'; }
menu() { view $D; sleep 4; hold text one.txt; order; }
A=$(menu); echo "      usual: $A"; [ "$(echo $A | cut -d' ' -f1,2)" = "Copy Move" ] && [ "$(echo $A | wc -w)" -ge 11 ] && pass "the usual menu is as always" || fail "usual menu"; shot menu-usual; adb shell input keyevent BACK; sleep 1; adb shell input keyevent BACK
adb shell am start -W -n $PKG/me.zhanghai.android.files.settings.SettingsActivity >/dev/null 2>&1; sleep 4
for _ in $(seq 16); do P=$(at text "Sort file menu"); [ -n "$P" ] && break; adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*3/10)) 500; sleep 1; done
tap text "Sort file menu"; [ -n "$(at text Permissions)$(at text Share)" ] && pass "its window opens" || fail "no window"
S1=$(at text Share); C1=$(at text Copy); echo "      Share $S1, Copy $C1"
set -- $S1; X=$1; Y=$2; set -- $C1; TY=$2
# Held, as a finger does it, and then up to the first place.
adb shell "input motionevent DOWN $X $Y; sleep 1; for i in 1 2 3 4 5 6 7 8 9 10; do input motionevent MOVE $X \$(($Y - ($Y - $TY + 40) * i / 10)); done; sleep 0.5; input motionevent UP $X $((TY-40))"; sleep 2; shot dragged
button OK; B=$(menu); echo "      after: $B"; shot menu-after
[ "$(echo $B | cut -d' ' -f1)" = Share ] && [ "$(echo $B | tr " " "\n" | sort)" = "$(echo $A | tr " " "\n" | sort)" ] && pass "Share comes first, and none is missing" || fail "the order is not kept"
tap text Share; sleep 2; adb shell dumpsys activity activities | grep -m1 -iE 'ResumedActivity.*(chooser|resolver|share)' >/dev/null && pass "and it shares" || { shot share; echo "      $(adb shell dumpsys activity activities | grep -m1 ResumedActivity)"; fail "it does not share"; }
adb shell am force-stop $PKG; adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 6; C=$(menu); [ "$C" = "$B" ] && pass "still so after closing the app" || fail "lost: $C"
end
