#!/usr/bin/env bash
set -u; . ./lib.sh
SCREEN=$PKG/me.zhanghai.android.files.extensions.OmPluginScreenActivity
adb root; adb wait-for-device; sleep 3
adb install -r -t apks/app-debug.apk || fail install
adb shell settings put global hide_error_dialogs 1; grants
adb shell mkdir -p /sdcard/om_tool /sdcard/Music; adb push plugin.omplugin /sdcard/om_tool/ >/dev/null; adb push songs/Rock songs/Jazz /sdcard/Music/ >/dev/null
adb shell 'echo true > /sdcard/om_tool/command.txt; echo 1 > /sdcard/om_tool/id.txt'
adb shell 'for f in /sdcard/Music/*/*.mp3; do am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$f; done; content call --method scan_volume --uri content://media --arg external_primary' >/dev/null 2>&1
for _ in 1 2 3; do
    adb shell am start -W -n $MAIN --es SHOW_DEMO_DIALOG tool_run >/dev/null 2>&1; sleep 10
    adb logcat -d -s OMToolE2E | grep -q "run end" && break; echo "      the plugin was not installed yet"
done
adb logcat -d -s OMToolE2E | tail -3
wait_text() { for _ in $(seq 1 ${2:-12}); do t=$(texts); case "$t" in *"$1"*) return 0 ;; *responding*) quiet ;; esac; sleep 1; done; return 1; }
open() { adb shell am start -W -n $SCREEN --es om.plugin org.openmanager.music >/dev/null 2>&1; }
playing() { adb shell dumpsys media_session | grep -A25 "$PKG" | grep -m1 -oE "state=(PlaybackState \{state=)?[A-Z_]*\(?[0-9]" ; }
store() { adb shell cat /data/data/$PKG/no_backup/om_music.json; }


top() { adb shell dumpsys activity activities | grep -m1 -E "(topResumedActivity|mResumedActivity|ResumedActivity)" | grep -oE "[A-Za-z]+Activity" | tail -1; }
is() { local got; got=$(top); [ "$got" = "$1" ] && pass "$2" || fail "$2: on top is $got"; }
plays() { case "$(playing)" in *"=3"*|*PLAYING*) pass "$1" ;; *) fail "$1: $(playing)" ;; esac; }
SIZE=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${SIZE%x*}; H=${SIZE#*x}; X=$((W/2)); A=$((H*25/100))
quiet; open; wait_text "Library" 25 || fail "home: $t"; sleep 4; shot 1-home
[ -n "$(at content-desc Back)" ] && pass "the arrow is in Home: $(at content-desc Back)" || fail "no arrow"
tap text Library; shot 2-library; [ -z "$(at content-desc Back)" ] && pass "not in the library" || fail "arrow in the library"
tap text "Music on this phone"; sleep 2; tap text Rock; sleep 1; tap text "Play all"; sleep 4
player() { [ "$(top)" = AudioPlayerActivity ] && return; p=$(at resource-id musicBar); adb shell input tap $p; sleep 3; }
player; is AudioPlayerActivity "the player is open"; shot 3-player; plays "it plays"
if [ "$PART" = gesture ]; then
adb shell input swipe $X $A $X $((A+H*9/100)) 900; sleep 2; is AudioPlayerActivity "a short swipe goes back up"; shot 4-short
adb shell input swipe $X $((H*60/100)) $X $((H*20/100)) 300; sleep 1; is AudioPlayerActivity "a swipe up does nothing"; shot 4-up; case "$(texts)" in *"first line"*) fail "a swipe up opened the lyrics";; esac
adb shell input swipe $X $A $X $((A+H*45/100)) 6000 & sleep 4; shot 5-half; wait; sleep 2
is OmPluginScreenActivity "a slow swipe shows the music list"; shot 6-list; plays "it goes on playing"; t=$(texts); echo "      $(echo "$t" | cut -c1-200)"
player; is AudioPlayerActivity "it opens again"; shot 7-again; adb shell input swipe $X $A $X $((A+H*18/100)) 90; sleep 2; is OmPluginScreenActivity "thrown down, it closes too"
player; adb shell input tap $X $((H*35/100)); sleep 2; shot 8-lyrics; adb shell input swipe $X $A $X $((A+H*40/100)) 500; sleep 2; is AudioPlayerActivity "on the lyrics it only scrolls"; shot 9-lyrics
adb shell input swipe $((W*2/10)) $((H*35/100)) $((W*9/10)) $((H*36/100)) 250; sleep 2; shot 10-cover
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 4; shot 11-land
adb shell input swipe $((H/4)) $((W*25/100)) $((H/4)) $((W*85/100)) 600; sleep 2; is OmPluginScreenActivity "on its side too"; shot 12-land-list; adb shell settings put system user_rotation 0; sleep 3
else
adb shell input keyevent 4; sleep 2
tap text Home; sleep 2; shot 13-home; tap content-desc Back || fail "no arrow"; sleep 2; n=$(top); shot 14-out; [ "$n" != OmPluginScreenActivity ] && [ "$n" != AudioPlayerActivity ] && pass "the arrow leaves OM Music: $n" || fail "still in $n"
plays "the music goes on in the app"; sleep 6; plays "and goes on"
adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 3; shot 15-files; [ -n "$(at resource-id musicBar)" ] && pass "the bar of the music is in the file list" || fail "no bar"
adb shell cmd statusbar expand-notifications; sleep 2; shot 16-notification; adb shell cmd statusbar collapse; sleep 1
tap resource-id musicBar; sleep 2; adb shell input swipe $X $A $X $((A+H*45/100)) 500; sleep 2; is FileListActivity "from the file list, it goes back to it"; plays "still playing"
fi
end
