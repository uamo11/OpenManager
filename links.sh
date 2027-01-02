#!/bin/bash
# A link to a folder among the documents of another app: to delete it must not touch the folder it points to.
. ./start.sh; [ "${APK:-}" = old.apk ] && OLD=1; adb install -r docs.apk >/dev/null || fail docs; adb shell am start -W -n com.om.docs/.A >/dev/null; sleep 3
F=/data/data/com.om.docs/files
ls_() { adb shell "cd $F/$1 && find . | sort" | tr -d '\r' | tr '\n' ' '; }
open_() { adb shell am start -W -n com.om.docs/.A --es open $1 -f 0x10008000 >/dev/null 2>&1; sleep 6; quiet; adb logcat -d -s OmDocs | grep -oE "grant .*" | tail -1 | sed 's/^/      /'; }
# del <name>: as a person, from the menu, and for good
del() { hold text "$1" || hold text "$1 ->" || hold text "$1 -&gt;" || { fail "$1 is not in the list"; shot no-$1; return; }; tap resource-id btnDelete; sleep 2; shot ask-$K-$1
  # Not to the recycle bin, if it is offered.
  C=$(ui | grep -oE '<node [^>]*class="android.widget.CheckBox"[^>]*>' | grep 'checked="true"' | grep -oE 'text="[^"]*"' | head -1 | cut -d'"' -f2); [ -n "$C" ] && tap text "$C"; shot ask2-$K-$1
  button Delete || button OK; sleep 6; shot after-$K-$1; echo "      $(texts | cut -c1-200)"; }
for K in mt plain; do
  echo "      == $K: $(ls_ $K)"; open_ $K; shot list-$K; echo "      $(texts | cut -c1-200)"
  adb logcat -c; del alink; T=$(ls_ $K); adb logcat -d -s OmDocs | grep -oE "(mt|plain) (list|delete).*" | sed 's/^/        /'
  case "$T" in *real0/keep/file0.txt*) pass "$K: the files of the real folder are still there" ;; *) fail "$K: THE FILES OF THE REAL FOLDER ARE GONE" ;; esac
  case "$T" in *tree/alink*) fail "$K: the link is still there" ;; *) pass "$K: the link is gone" ;; esac
  open_ $K; adb logcat -c; del holder; T=$(ls_ $K); adb logcat -d -s OmDocs | grep -oE "(mt|plain) (list|delete).*" | sed 's/^/        /'
  case "$T" in *real1/keep/file1.txt*) pass "$K: deleting the folder that holds a link, too" ;; *) fail "$K: GONE WITH THE FOLDER THAT HELD THE LINK" ;; esac
  case "$T" in *tree/holder*) fail "$K: that folder is still there: $T" ;; *) pass "$K: and that folder is gone" ;; esac
  open_ $K; del folder; T=$(ls_ $K); case "$T" in *tree/folder*) fail "$K: a usual folder is still there" ;; *tree/one.txt*) pass "$K: a usual folder is deleted, and the rest stays" ;; *) fail "$K: too much was deleted: $T" ;; esac
done
end
