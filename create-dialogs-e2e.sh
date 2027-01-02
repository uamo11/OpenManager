#!/usr/bin/env bash
# "Create archive" and the dialogs that ask for a name: right above the keyboard while it is shown and
# in the middle of the screen without it, one row of formats that opens, and archives with the .om
# extension, on a real Android.
#   bash tools/create-dialogs-e2e.sh [debug apk to install]
# Screenshots and dumps go to out/. It fails (exit 1) if any check does.
set -u
OM=""
PKG=com.y.om; MAIN=$PKG/me.zhanghai.android.files.filelist.FileListActivity
OUT=out; mkdir -p "$OUT"; FAILED=0; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
S=/storage/emulated/0; D=$S/om_dlg; NAME=om_dlg_src
adb shell settings put global hide_error_dialogs 1
pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }; log() { echo "      $*"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }

cat > "$W/ui.py" <<'P'
import html, re, sys
nodes = []
for text in re.findall(r"<node [^>]*>", open(sys.argv[1], encoding="utf-8", errors="replace").read()):
    at = {k: html.unescape(v) for k, v in re.findall(r' ([\w-]+)="([^"]*)"', text)}
    at["b"] = list(map(int, re.findall(r"-?\d+", at.get("bounds", "[0,0][0,0]"))))
    nodes.append(at)
def rid(n): return n.get("resource-id", "").split("/")[-1]
what, args = sys.argv[2], sys.argv[3:]
if what == "root":  # the bounds of the window
    if nodes: print(*nodes[0]["b"])
elif what in ("bounds", "center", "attr"):  # by id
    for n in nodes:
        if rid(n) == args[0]:
            a, b, c, d = n["b"]
            print(*(n["b"] if what == "bounds" else ((a + c) // 2, (b + d) // 2) if what == "center" else (n.get(args[1], ""),)))
            break
elif what == "text":  # the center of the first node with this text
    for n in nodes:
        if n.get("text", "").lower() == args[0].lower():
            a, b, c, d = n["b"]; print((a + c) // 2, (b + d) // 2); break
elif what == "texts":
    print("|".join(n["text"] for n in nodes if n.get("text")))
elif what == "types":  # the formats that are shown and the rows they are in
    radios = [n for n in nodes if rid(n).endswith("Radio")]
    print(len(radios), len({(n["b"][1] + n["b"][3]) // 2 for n in radios}), ",".join(rid(n)[:-5] for n in radios))
P
cat > "$W/windows.py" <<'P'
import re, sys
text = sys.stdin.read().replace("\r", "")
sections = re.split(r"(?m)^\s*Window #\d+ ", text)[1:]
def frame(section):
    m = re.search(r"\bmFrame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", section) or \
        re.search(r"\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", section)
    return list(map(int, m.groups())) if m else None
if sys.argv[1] == "popup":  # the frame of the drop-down list, which uiautomator does not see
    for s in sections:
        if "PopupWindow:" in s.split("\n")[0] and frame(s):
            print(*frame(s)); break
else:  # the first pixel of the keyboard
    m = re.search(r"InsetsSource[^\n]*(?:ITYPE_IME|type=ime)[^\n]*frame=\[-?\d+,(-?\d+)\]\[-?\d+,(-?\d+)\][^\n]*visible=true", text)
    if m and int(m.group(2)) > int(m.group(1)):
        print(m.group(1)); sys.exit()
    for s in sections:
        if "InputMethod" in s.split("\n")[0] and frame(s):
            m = re.search(r"[cC]ontentInsets=\[-?\d+,(\d+)\]\[-?\d+,-?\d+\]", s[s.find("mGiven"):]) if "mGivenContentInsets" in s else None
            print(frame(s)[1] + (int(m.group(1)) if m else 0)); break
P
dump() {
    adb shell rm -f /data/local/tmp/ui.xml; : > "$W/ui.xml"
    for _ in 1 2 3; do
        timeout 45 adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1
        timeout 30 adb shell cat /data/local/tmp/ui.xml > "$W/ui.xml" 2>/dev/null
        grep -q "<node" "$W/ui.xml" && return 0
        sleep 1
    done
    return 1
}
ui() { python3 -I "$W/ui.py" "$W/ui.xml" "$@"; }            # of the last dump
windows() { adb shell dumpsys window windows 2>/dev/null | python3 -I "$W/windows.py" "$1"; }
tap_id() { local p; dump; p=$(ui center "$1"); [ -n "$p" ] && adb shell input tap $p; }
keyboard_shown() { adb shell dumpsys input_method | grep -q "mInputShown=true"; }
wait_keyboard() { # wait_keyboard <yes|no>, and for the dialog to have moved
    for _ in $(seq 1 20); do
        if keyboard_shown; then [ "$1" = yes ] && break; else [ "$1" = no ] && break; fi
        sleep 0.5
    done
    sleep 2
}
demo() { # demo <dialog> [file]
    adb shell am start -W -n "$MAIN" --es SHOW_DEMO_DIALOG "$1" ${2:+--es DEMO_FILE "$2"} >/dev/null 2>&1; sleep 5
}

API=$(adb shell getprop ro.build.version.sdk | tr -d "\r")
SIZE=$(adb shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+'); HEIGHT=${SIZE#*x}
DENSITY=$(adb shell wm density | tail -1 | grep -oE '[0-9]+$')
dp() { echo $(( $1 * DENSITY / 160 )); }
abs() { echo $(( $1 < 0 ? -($1) : $1 )); }

check_above() { # check_above <name>: the window ends where the keyboard begins
    dump; local top root bottom; top=$(windows ime); root=$(ui root); shot "$1_keyboard"
    keyboard_shown || { fail "$1: the keyboard is not shown"; return; }
    [ -n "$top" ] && [ -n "$root" ] || { fail "$1: no positions (keyboard '$top', dialog '$root')"; return; }
    bottom=$(echo "$root" | cut -d' ' -f4)
    # Until Android 10 the system puts it in the middle of the room above the keyboard.
    if [ "$(abs $((top - bottom)))" -le "$(dp 24)" ] || { [ "$API" -lt 30 ] && [ "$bottom" -le "$top" ]; }; then
        pass "$1: right above the keyboard (dialog ends at $bottom, keyboard begins at $top)"
    else
        fail "$1: the dialog ends at $bottom and the keyboard begins at $top"
    fi
}
check_centred() { # check_centred <name>
    dump; local root y1 y2 middle; root=$(ui root); shot "$1_no_keyboard"
    if keyboard_shown; then fail "$1: the keyboard is still shown"; return; fi
    [ -n "$root" ] || { fail "$1: no dialog"; return; }
    y1=$(echo "$root" | cut -d' ' -f2); y2=$(echo "$root" | cut -d' ' -f4); middle=$(((y1 + y2) / 2))
    # The whole screen is the activity: Back closed the dialog too.
    if [ $((y2 - y1)) -ge $((HEIGHT * 85 / 100)) ]; then fail "$1: the dialog is gone ($root)"; return; fi
    if [ "$(abs $((middle - HEIGHT / 2)))" -le "$(dp 48)" ]; then
        pass "$1: in the middle without the keyboard ($y1 to $y2 of $HEIGHT)"
    else
        fail "$1: not in the middle without the keyboard ($y1 to $y2 of $HEIGHT)"
    fi
}
check_position() { # check_position <name>: with, without and again with the keyboard
    wait_keyboard yes; check_above "$1"
    adb shell input keyevent KEYCODE_BACK; wait_keyboard no; check_centred "$1"
    # Not a move that goes on for ever.
    local a b; dump; a=$(ui root); sleep 2; dump; b=$(ui root)
    [ "$a" = "$b" ] && pass "$1: stays in its place" || fail "$1: it moves by itself ($a, then $b)"
}

[ -n "${1:-}" ] && { adb install -r -t "$1" | tail -1; }
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE POST_NOTIFICATIONS; do adb shell pm grant $PKG android.permission.$p >/dev/null 2>&1; done
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1
adb shell settings put global hide_error_dialogs 1
# The emulator has a hardware keyboard: without this it shows no other.
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 0
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); log "Android SDK $SDK, $SIZE at $DENSITY dpi"

python3 -I - "$W/$NAME" <<'P'
import os, random, sys
root = sys.argv[1]; r = random.Random(7)
for name, data in (("readme.txt", b"an .om archive\n" * 20000), ("a/noise.bin", r.randbytes(300_000)), ("a/b/empty.dat", b"")):
    path = os.path.join(root, name); os.makedirs(os.path.dirname(path), exist_ok=True); open(path, "wb").write(data)
P
adb shell "rm -rf $D; mkdir -p $D"; adb push "$W/$NAME" "$D/" >/dev/null
adb shell "find $S -maxdepth 3 -name '$NAME.om*' -exec rm -f {} +" >/dev/null 2>&1
adb logcat -c
adb shell am force-stop $PKG; adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 8

echo "=== Where the dialogs are ==="
if [ "${ONLY:-}" != others ]; then
demo create_archive $D/$NAME; check_position create_archive
echo "=== One row of formats ==="
# Without the keyboard, all of the dialog is seen.
types=$(ui types); more=$(ui center moreTypesButton); desc=$(ui attr moreTypesButton content-desc)
log "formats: $types · arrow at ${more:-?} ($desc)"
row_y=$(ui center zipRadio | cut -d' ' -f2)
if [ "$types" = "3 1 zip,sevenZ,tarGz" ] && [ -n "$more" ] && [ "$(abs $((${more#* } - row_y)))" -le "$(dp 4)" ]; then
    pass "one row: .zip, .7z, .tar.gz and the arrow"
else
    fail "not a row with three formats and the arrow: $types, arrow at ${more:-?}"
fi
[ -n "$more" ] && adb shell input tap $more; sleep 1; dump; shot types_expanded
types=$(ui types); again=$(ui center moreTypesButton); desc2=$(ui attr moreTypesButton content-desc)
log "formats: $types · arrow at ${again:-?} ($desc2)"
if [ "${types%% *}" -gt 3 ] && [[ ",${types##* }," == *,om,* ]] && [ "$(ui center omRadio | cut -d' ' -f2)" -gt "$(ui center zipRadio | cut -d' ' -f2)" ] \
    && [ "${again%% *}" = "${more%% *}" ] && [ -n "$desc2" ] && [ "$desc2" != "$desc" ]; then
    pass "the arrow shows the rest below, .om among them, and says it hides them now"
else
    fail "the formats did not expand: $types, arrow ${more:-?} -> ${again:-?} ($desc -> $desc2)"
fi
[ -n "$again" ] && adb shell input tap $again; sleep 1; dump
[ "$(ui types)" = "3 1 zip,sevenZ,tarGz" ] && pass "the arrow collapses them again" || fail "still expanded: $(ui types)"
tap_id moreTypesButton; sleep 1; tap_id omRadio; sleep 1; dump; shot types_om
if [ "$(ui types)" = "3 1 zip,sevenZ,om" ] && [ "$(ui attr omRadio checked)" = true ] && [ "$(ui attr zipRadio checked)" = false ]; then
    pass "choosing .om collapses the formats with it in the row"
else
    fail "after choosing .om: $(ui types), checked=$(ui attr omRadio checked)"
fi

echo "=== The list of levels opens at the first tap ==="
tap_id nameEdit; wait_keyboard yes; check_above create_archive_again
dump; before=$(ui bounds levelEdit)
pos=$(ui center levelEdit); [ -n "$pos" ] && adb shell input tap $pos; sleep 1
# The list opens at once, above the keyboard: nothing moves (TG #1335).
adb shell dumpsys window > "$OUT/windows_list.txt" 2>/dev/null; popup=$(windows popup); field=$before; shot level_list
log "field at ${field:-?}, list at ${popup:-?}"
keyboard_shown && pass "the list leaves the keyboard open" || fail "the list closed the keyboard"
if [ -n "$popup" ] && [ -n "$field" ]; then
    read -r _ ptop _ pbottom <<< "$popup"; read -r fx1 ftop fx2 fbottom <<< "$field"
    # Six levels do not fit below the field: it may cover it, but not go away from it.
    if [ "$ptop" -le $((fbottom + $(dp 40))) ] && [ "$pbottom" -ge $((ftop - $(dp 40))) ]; then
        pass "the first tap opens the list at its field"
    else
        fail "the list ($popup) is away from its field ($field)"
    fi
    ime=$(windows ime)
    [ -n "$ime" ] && [ "$pbottom" -le $((ime + $(dp 8))) ] && pass "the list ends above the keyboard" || fail "the list ends at $pbottom and the keyboard begins at ${ime:-?}"
    [ $((pbottom - ptop)) -ge "$(dp 264)" ] && pass "the six levels are in sight" || fail "the list is $((pbottom - ptop)) px high: some levels are out of sight"
    # Fastest: the second one.
    adb shell input tap $(((fx1 + fx2) / 2)) $((ptop + $(dp 74))); sleep 1
else
    fail "the first tap did not open the list"
fi
dump; level=$(ui attr levelEdit text); [ "$level" = Fastest ] && pass "Fastest is chosen" || fail "the level is '$level', not Fastest"
field=$(ui bounds levelEdit); shot level_chosen
[ "$field" = "$before" ] && pass "the dialog stays where it was" || fail "the field moved from $before to $field"

echo "=== The .om archive ==="
pos=$(ui center button1); [ -n "$pos" ] && adb shell input tap $pos
OM=""
for _ in $(seq 1 30); do OM=$(adb shell "find $S -maxdepth 3 -name '$NAME.om'" 2>/dev/null | tr -d '\r' | head -1); [ -n "$OM" ] && break; sleep 1; done
sleep 5; shot om_created; log "made: ${OM:-nothing}"
saved=$(adb shell "run-as $PKG cat shared_prefs/${PKG}_preferences.xml" 2>/dev/null | grep -o 'key_create_archive_level" value="[0-9]*"' | grep -oE '[0-9]+')
[ "$saved" = 1 ] && pass "the level is saved" || fail "saved level: '${saved:-none}', not 1"
[ -n "$OM" ] && adb pull "$OM" "$W/$NAME.om" >/dev/null 2>&1
if [ "$(head -c 6 "$W/$NAME.om" 2>/dev/null | od -An -tx1 | tr -d ' ')" = 377abcaf271c ]; then
    pass "the .om is a 7z ($(stat -c %s "$W/$NAME.om") bytes)"
else
    fail "the .om is not a 7z"
fi
Z=$(command -v 7z || command -v 7zz || command -v 7za || true)
if [ -n "$Z" ]; then "$Z" t "$W/$NAME.om" >"$OUT/7z.txt" 2>&1 && pass "7-Zip opens it" || fail "7-Zip does not open it (see 7z.txt)"; fi
demo create_archive $D/$NAME; adb shell input keyevent KEYCODE_BACK; wait_keyboard no; dump; shot remembered
[ "$(ui attr levelEdit text)" = Fastest ] && [ "$(ui types)" = "3 1 zip,sevenZ,om" ] && [ "$(ui attr omRadio checked)" = true ] \
    && pass "the format and the level are remembered" || fail "remembered: $(ui types), level '$(ui attr levelEdit text)'"

tree() { (cd "$1" 2>/dev/null && find . -type f -exec md5sum {} + | sort -k2 | md5sum | cut -c1-32); }
WANT=$(tree "$W/$NAME")
extract() { # extract <file on the phone> <name of the check>
    adb shell "rm -rf $D/out; mkdir -p $D/out"; rm -rf "$W/got"
    adb shell am start -W -n "$MAIN" --es DEMO_EXTRACT "$1" --es DEMO_EXTRACT_TO "$D/out" >/dev/null 2>&1
    for _ in $(seq 1 20); do
        sleep 1; rm -rf "$W/got"; adb pull "$D/out" "$W/got" >/dev/null 2>&1
        [ "$(tree "$W/got/$NAME/$NAME")" = "$WANT" ] && { pass "$2"; return; }
        [ "$(tree "$W/got/$NAME")" = "$WANT" ] && { pass "$2"; return; }
    done
    fail "$2: $(find "$W/got" -type f 2>/dev/null | tr '\n' ' ')"
}
if [ -s "$W/$NAME.om" ]; then
    adb shell mkdir -p $D/list; adb push "$W/$NAME.om" "$D/list/" >/dev/null
    python3 -I - "$W/$NAME.om" "$W/parts" <<'P'
import os, sys
data = open(sys.argv[1], "rb").read(); os.makedirs(sys.argv[2]); size = 100_000
for i in range(0, len(data), size):
    open(os.path.join(sys.argv[2], "%s.%03d" % (os.path.basename(sys.argv[1]), i // size + 1)), "wb").write(data[i:i + size])
P
    adb shell mkdir -p $D/parts; adb push "$W/parts/." "$D/parts/" >/dev/null
    adb shell am force-stop $PKG; adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 5
    extract "$D/list/$NAME.om" "the .om is extracted by the native engine"
    extract "$D/parts/$NAME.om.002" "a split .om is extracted from any of its parts"
    # The other extractor, with the setting off.
    adb shell am force-stop $PKG; P=shared_prefs/${PKG}_preferences.xml
    adb shell "run-as $PKG sed -i 's#</map>#<boolean name=\"key_native_extract\" value=\"false\" /></map>#' $P"
    adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 5
    extract "$D/list/$NAME.om" "the .om is extracted by libarchive"
    adb shell am force-stop $PKG
    adb shell "run-as $PKG sed -i 's#<boolean name=\"key_native_extract\" value=\"false\" */>##' $P"
    # A tap opens it like a folder.
    adb shell am start -W -n "$MAIN" -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "file://$D/list" >/dev/null 2>&1; sleep 6
    dump; shot om_listed; pos=$(ui text "$NAME.om")
    if [ -n "$pos" ]; then
        adb shell input tap $pos; sleep 5; dump
        pos=$(ui text "$NAME"); [ -n "$pos" ] && { adb shell input tap $pos; sleep 3; dump; }
        shot om_opened
        case "$(ui texts)" in *readme.txt*) pass "a tap on the .om opens it" ;; *) fail "a tap on the .om: $(ui texts | cut -c1-300)" ;; esac
    else
        fail "the .om is not listed: $(ui texts | cut -c1-300)"
    fi
    # "com.y.om" ends like one of these archives, but it is the folder of the app.
    adb shell am force-stop $PKG; adb shell mkdir -p $D/com.y.om/inside
    adb shell am start -W -n "$MAIN" -a android.intent.action.VIEW --es $PKG.extra.PATH_URI "file://$D" >/dev/null 2>&1; sleep 6
    dump; pos=$(ui text com.y.om); [ -n "$pos" ] && adb shell input tap $pos; sleep 3; dump
    case "$(ui texts)" in *inside*) pass "a folder called com.y.om is a folder" ;; *) fail "the folder com.y.om: $(ui texts | cut -c1-300)" ;; esac
fi

fi; if [ "${ONLY:-}" != archive ]; then
echo "=== The other dialogs ==="
for case in create_folder: create_file: create_choice: rename_file:$D/$NAME/readme.txt jump_to_path: search_prompt:; do
    adb shell am force-stop $PKG; adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 5
    demo "${case%%:*}" "${case#*:}"; check_position "${case%%:*}"
done
fi; if [ "${ONLY:-}" != others ]; then
echo "=== Turned ==="
adb shell am force-stop $PKG; adb shell am start -W -n "$MAIN" >/dev/null 2>&1; sleep 5
demo create_archive $D/$NAME; keyboard_shown && adb shell input keyevent KEYCODE_BACK; wait_keyboard no
tap_id moreTypesButton; sleep 1; dump; before=$(ui types)
adb shell settings put system user_rotation 1; sleep 5
keyboard_shown && { adb shell input keyevent KEYCODE_BACK; sleep 2; }
dump; shot landscape; after=$(ui types); adb shell settings put system user_rotation 0; sleep 3
dump; shot portrait_again; back=$(ui types)
log "expanded: $before · turned: ${after:-?} · back: ${back:-?}"
[ "${before%% *}" -gt 3 ] 2>/dev/null && [ "$back" = "$before" ] && pass "still expanded after turning the screen" \
    || fail "the formats after turning: $before -> $back"

fi
adb logcat -d > "$OUT/logcat.txt" 2>/dev/null
grep -q "Process: $PKG" "$OUT/logcat.txt" && { fail "the app crashed"; grep -A15 "FATAL EXC" "$OUT/logcat.txt" | head -40; }
adb shell am force-stop $PKG; adb shell rm -rf $D; [ -n "$OM" ] && adb shell rm -f "$OM"
[ $FAILED = 0 ] && echo "ALL PASSED" || { echo "SOME FAILED"; exit 1; }
