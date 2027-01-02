#!/bin/bash
# The firewall with its lists, as a person with root uses it: what has to be blocked is, and the rest works.
set -u; . ./lib.sh
ACT=$PKG/me.zhanghai.android.files.appmanager.firewall.FirewallBlocklistsActivity; L=/data/data/$PKG/no_backup/firewall/blocklists
adb root >/dev/null; adb wait-for-device; sleep 3; adb shell setenforce 0
adb push su /data/local/tmp/omsu >/dev/null
# The one of Android, that can be any user: the other one covers it.
adb shell 'cp $(which su) /data/local/tmp/realsu; chmod 755 /data/local/tmp/realsu'
cat > root.sh <<'R'
[ -f /system/xbin/su ] && cmp -s /system/xbin/su /data/local/tmp/omsu && exit 0
mount -t tmpfs -o mode=755 tmpfs /system/xbin && cp /data/local/tmp/omsu /system/xbin/su && chmod 755 /system/xbin/su
R
adb push root.sh /data/local/tmp/root.sh >/dev/null; adb shell sh /data/local/tmp/root.sh
adb shell 'for p in 1 $(pidof zygote64) $(pidof zygote); do nsenter -t $p -m -- /system/bin/sh /data/local/tmp/root.sh; done'
adb shell '/system/xbin/su --daemon >/data/local/tmp/su.log 2>&1 </dev/null &'; sleep 2
adb install -r -t -g app.apk >/dev/null || { fail install; end; }
adb shell settings put global hide_error_dialogs 1; grants; adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 8; quiet
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}
up() { for _ in 1 2 3 4; do adb shell input swipe $((W/2)) $((H*3/10)) $((W/2)) $((H*9/10)) 200; done; sleep 1; }
# press <attr> <value>: looks for it from the top of the screen
press() { up; for _ in 1 2 3 4 5 6 7; do tap "$1" "$2" && return 0; adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*4/10)) 700; sleep 1; done; fail "$2 is not on the screen"; shot "no-$(echo $2 | tr -cd a-zA-Z)"; return 1; }
# A user with network that is no app: what any app would get.
APP=$(adb shell pm list packages -U com.android.chrome | grep -oE 'uid:[0-9]+' | head -1 | cut -d: -f2); echo "      as the browser, $APP"
FW="$(dirname "$(adb shell pm path $PKG | head -1 | tr -d '\r' | sed 's/^package://')")/lib/$(adb shell getprop ro.product.cpu.abi | tr -d '\r')/libomfw.so"
status() { adb shell "$FW status" </dev/null | tr -d '\r' | cut -c1-300; }
cat > net.sh <<'N'
# net.sh <file>: one line for each place, with "ok" if it answers anything
while read -r u; do
  ( case $u in
      *:*) h=${u%:*}; p=${u##*:}; toybox nc -w 6 $h $p </dev/null >/dev/null 2>&1 && echo "ok $u" || echo "no $u" ;;
      *) toybox nc -w 6 $u 443 </dev/null >/dev/null 2>&1 && echo "ok $u" || echo "no $u" ;;
    esac ) &
done < $1
wait
N
cat > apps.txt <<'N'
www.google.com
play.googleapis.com
android.clients.google.com
connectivitycheck.gstatic.com
www.youtube.com
youtubei.googleapis.com
web.whatsapp.com
g.whatsapp.net:443
mtalk.google.com:5228
149.154.167.50:443
telegram.org
www.instagram.com
i.instagram.com
graph.facebook.com
x.com
www.tiktok.com
open.spotify.com
www.netflix.com
www.paypal.com
login.microsoftonline.com
outlook.office365.com
www.apple.com
github.com
api.github.com
www.cloudflare.com
www.amazon.com
www.mercadolibre.com
discord.com
gateway.discord.gg
zoom.us
maps.googleapis.com
www.wikipedia.org
www.bbva.com
www.reddit.com
1.0.0.1:443
N
adb push net.sh apps.txt /data/local/tmp/ >/dev/null; adb shell chmod 644 /data/local/tmp/net.sh /data/local/tmp/apps.txt
net() { adb shell "/data/local/tmp/realsu $APP,$APP,3003 sh /data/local/tmp/net.sh /data/local/tmp/$1" </dev/null 2>/dev/null | tr -d '\r' | sort; }
netd_cpu() { adb shell 'cat /proc/$(pidof netd)/stat' | awk '{print $14+$15}'; }
netd_ram() { adb shell 'grep VmRSS /proc/$(pidof netd)/status' | tr -s '\t ' ' ' | cut -d' ' -f2; }
# lookup: milliseconds of a name that does not exist, 30 times, and the CPU of netd
lookup() { local a b; a=$(netd_cpu); b=$(adb shell 'a=$(date +%s%N); for i in $(seq 30); do ping -c 1 -W 1 noname$i.invalid >/dev/null 2>&1; done; echo $((($(date +%s%N)-a)/30000000))' | tr -d '\r'); echo "$b ms each, netd $(( $(netd_cpu) - a )) hundredths of a second of CPU, $(netd_ram) KB"; }
address() { adb shell "ping -c 1 -W 1 $1 2>&1" | head -1 | grep -oE '\([0-9a-f.:]+\)' | head -1; }
which_nc=$(adb shell 'which curl nc su | tr "\n" " "'); echo "      tools: $which_nc"

net apps.txt > out/before.txt; echo "      without the firewall: $(grep -c ^ok out/before.txt) of $(wc -l < apps.txt) places answer"; grep ^no out/before.txt | sed 's/^/      /'
BAD="app-measurement.com ads.facebook.com ads.tiktok.com unityads.unity3d.com"
for d in $BAD; do echo "      before: $d $(address $d)"; done
adb shell "/data/local/tmp/realsu $APP,$APP,3003 toybox nc -w 5 1.1.1.1 443 </dev/null" && echo "      before: 1.1.1.1 answers" || echo "      before: 1.1.1.1 does not answer"
echo "      lookup without lists: $(lookup)"

echo "=== The two categories"
adb shell am start -W -n $ACT >/dev/null 2>&1; sleep 6; quiet; shot 1-lists
press content-desc "Ads, trackers and telemetry"; press content-desc "Malware, phishing and C2"
files() { adb shell "ls $L" 2>/dev/null | grep -cE '^(hagezi_multi|hagezi_tif_mini|firehol_l1)\.txt'; }
for _ in $(seq 40); do [ "$(files)" = 3 ] && break; sleep 4; done; sleep 4
[ "$(files)" = 3 ] && pass "each category downloads the lists to begin with" || fail "downloaded: $(adb shell ls $L | tr '\n' ' ')"
press content-desc "Bitwire Outbound IP Blocklist"; for _ in $(seq 20); do adb shell ls $L | grep -q bitwire && break; sleep 3; done
echo "=== A list of our own"
press text "Add a list"; sleep 1; for x in raw. githubusercontent .com/ uamo11/ OpenManager /refs/ heads/ ci/rapl /lista.txt; do adb shell input text "$x"; sleep 1; done; adb shell input keyevent BACK; sleep 2
tap text "It is a list of IP addresses"; shot 2-add; button OK; sleep 6
adb shell "cat $L/custom*.txt" 2>/dev/null | grep -q '^1.1.1.1/32' && pass "a list of our own is added and downloaded" || { fail "the list of our own"; shot 2-added; adb shell "ls $L; cat $L/lists.json" | cut -c1-900; }
adb shell "wc -lc $L/*.txt" | sed 's/^/      /'

echo "=== It blocks"
sleep 5; press content-desc "Block domains in /etc/hosts"; sleep 2; shot 3-hosts-a; for _ in $(seq 20); do adb shell 'grep -c 0.0.0.0 /system/etc/hosts' | grep -qE '[0-9]{4}' && break; sleep 2; done; shot 3-hosts
if ! adb shell 'grep -q "^0.0.0.0" /system/etc/hosts'; then
    fail "the names are not in /etc/hosts"; tail -60 <(adb shell cat /data/local/tmp/su.log) | cut -c1-400 | sed 's/^/      /'; adb shell 'ls -lZ /data/adb /system/etc/hosts; nsenter -t 1 -m grep hosts /proc/self/mountinfo; getprop ro.build.version.sdk' | sed 's/^/      /'
    press content-desc "Block domains in /etc/hosts"; sleep 12; adb shell 'grep -q "^0.0.0.0" /system/etc/hosts' && echo "      the second time it does"
fi
echo "      names in /etc/hosts: $(adb shell 'grep ^0.0.0.0 /system/etc/hosts | wc -w') in $(adb shell 'grep -c 0.0.0.0 /system/etc/hosts') lines ($(adb shell 'wc -c < /system/etc/hosts') bytes)"
adb shell am start -W -S -n "$MAIN" --es SHOW_DEMO_DIALOG firewall --es DEMO_FW_BLOCK com.android.camera2,com.android.settings --ez DEMO_FW_ENABLED true >/dev/null; sleep 15; shot 4-firewall
S=$(status); echo "      $S"; echo "$S" | grep -q '"blocklist":true' && pass "its rules look at the lists of addresses" || fail "its rules do not look at the lists of addresses"; echo "$S" | grep -q '"active":true' && pass "the firewall is on with root" || { fail "the firewall is not on"; adb logcat -d -s OMFirewall | grep -v "	at " | tail -5; }
adb shell setenforce 1; sleep 1
for d in $BAD; do a=$(address $d); case "$a" in "(0.0.0.0)"|"(127.0.0.1)") pass "$d is blocked" ;; *) fail "$d goes to ${a:-nowhere}" ;; esac; done
adb shell setenforce 0
adb shell "/data/local/tmp/realsu $APP,$APP,3003 toybox nc -w 5 1.1.1.1 443 </dev/null" && fail "1.1.1.1 is reached although it is in a list" || pass "an address of a list is blocked"
# Some addresses that the real lists bring
n=0; for ip in $(adb shell "cat $L/bitwire_outbound.txt" | tr -d '\r' | grep '/32' | cut -d/ -f1 | shuf -n 6 --random-source=test.sh); do r=$(adb shell "/data/local/tmp/realsu $APP,$APP,3003 toybox nc -w 4 $ip 443 </dev/null 2>&1; echo \$?" | tr -d '\r' | tr '\n' ' '); echo "      $ip: $r"; echo "$r" | grep -qiE 'refused|unreachable|prohibited|not permitted' && n=$((n+1)); done
[ $n -ge 5 ] && pass "$n of 6 addresses of Bitwire are refused by the phone" || fail "only $n of 6 addresses of Bitwire are refused"
echo "=== The rest works"
net apps.txt > out/after.txt; LOST=$(comm -23 <(grep ^ok out/before.txt) <(grep ^ok out/after.txt))
[ -n "$LOST" ] && { sleep 5; net apps.txt > out/after2.txt; LOST=$(comm -23 <(echo "$LOST") <(grep ^ok out/after2.txt)); }
[ -z "$LOST" ] && pass "all the $(grep -c ^ok out/before.txt) places still answer" || fail "no longer answer: $(echo $LOST)"
adb shell dumpsys connectivity | grep -E 'NetworkAgentInfo' | head -3 | grep -q VALIDATED && pass "Android says that there is Internet" || fail "Android says that there is no Internet"
echo "      lookup with the lists: $(lookup)"
echo "=== What it takes"
P=$(adb shell pidof $PKG | awk '{print $1}'); adb shell input keyevent HOME; sleep 5; c() { adb shell "cat /proc/$P/stat" | awk '{print $14+$15}'; }; a=$(c); sleep 30; b=$(c); echo "      OpenManager in the background for 30 s: $((b-a)) hundredths of a second of CPU"; [ $((b-a)) -lt 60 ] && pass "it rests" || fail "it goes on working"
echo "      its memory:$(adb shell dumpsys meminfo $PKG | grep -m1 TOTAL | tr -s ' ') · engine: $(adb shell 'ps -A -o PID,RSS,ARGS' | grep -i omfw | grep -v grep | tr -s ' ' | tr '\n' ';')"

echo "=== Encrypted DNS"
adb shell am start -W -n $ACT >/dev/null 2>&1; sleep 5
mode() { echo "$(adb shell settings get global private_dns_mode | tr -d '\r') $(adb shell settings get global private_dns_specifier | tr -d '\r')"; }
WAS=$(mode); echo "      it was: $WAS"
press text "Private DNS of Android"; sleep 2; shot 5-dns; tap text "Another server…"; sleep 1; adb shell input keyevent MOVE_END; adb shell input text "dns.does-not-exist.example"; button OK; sleep 9
[ "$(mode)" = "$WAS" ] && pass "with a server that does not answer nothing is changed" || fail "it was changed to $(mode)"
press text "Private DNS of Android"; sleep 2; tap text "Cloudflare · one.one.one.one"; sleep 8; shot 6-cloudflare
[ "$(mode)" = "hostname one.one.one.one" ] && pass "Cloudflare is chosen, with its address in a list of ours" || fail "the DNS is $(mode)"
adb shell dumpsys connectivity | grep -ioE 'PrivateDns[A-Za-z]*: [^ }]*|UsePrivateDns: [a-z]*|ValidatedPrivateDnsAddresses: \[[^]]*\]' | sort -u | head -5 | sed 's/^/      /'
adb shell dumpsys connectivity | grep -E 'ValidatedPrivateDnsAddresses: \[ ?/?[0-9a-f]' >/dev/null && pass "Android uses it encrypted" || fail "Android does not use it"
net apps.txt > out/dns.txt; LOST=$(comm -23 <(grep ^ok out/after.txt) <(grep ^ok out/dns.txt)); [ -n "$LOST" ] && { sleep 5; net apps.txt > out/dns2.txt; LOST=$(comm -23 <(echo "$LOST") <(grep ^ok out/dns2.txt)); }
[ -z "$LOST" ] && pass "and all still answers" || fail "with it, no longer answer: $(echo $LOST)"
a=$(address app-measurement.com); case "$a" in "(0.0.0.0)"|"(127.0.0.1)") pass "and what was blocked still is" ;; *) fail "app-measurement.com goes to $a" ;; esac
press text "Private DNS of Android"; sleep 2; tap text Automatic; sleep 3; [ "$(mode | cut -d' ' -f1)" = opportunistic ] && pass "back to automatic" || fail "the DNS is $(mode)"

echo "=== All off"
press content-desc "Block domains in /etc/hosts"; sleep 6
case "$(address app-measurement.com)" in "(0.0.0.0)"|"(127.0.0.1)"|"") fail "app-measurement.com is still blocked" ;; *) pass "the names are free again" ;; esac
adb shell am start -W -S -n "$MAIN" --es SHOW_DEMO_DIALOG firewall --es DEMO_FW_BLOCK com.android.camera2 --ez DEMO_FW_ENABLED false >/dev/null; sleep 10
status | grep -q '"active":false' && pass "no rule is left" || fail "rules are left: $(status)"
adb shell "/data/local/tmp/realsu $APP,$APP,3003 toybox nc -w 5 1.1.1.1 443 </dev/null" && pass "1.1.1.1 answers again" || fail "1.1.1.1 does not answer"
adb logcat -d -s OMFirewall OMBlocklists > out/fw.txt
end
