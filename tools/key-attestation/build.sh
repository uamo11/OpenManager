#!/bin/sh
# Builds the code of the Key Attestation plugin: code.jar, the same on every machine.
#   sh tools/key-attestation/build.sh <new folder>
# The app only loads the one whose SHA-256 is in OmPluginCode.kt.
set -eu
here=$(cd "$(dirname "$0")" && pwd); root=$(cd "$here/../.." && pwd)
[ ! -e "$1" ] || { echo "$1 already exists: give a new folder"; exit 1; }
mkdir -p "$1"; out=$(cd "$1" && pwd)
mkdir "$out/api" "$out/impl" "$out/dex"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
android=${ANDROID_JAR:-$(ls -d "$sdk"/platforms/android-[0-9]* | sort -V | tail -1)/android.jar}
grep '/r8-' "$here/../java-tools/libs.txt" | while read -r sum url; do
    curl -sSfL --retry 5 --retry-all-errors -o "$out/r8.jar" "${R8_URL:-$url}"
    echo "$sum  $out/r8.jar" | sha256sum -c --quiet
done
javac --release 8 -Xlint:-options -proc:none -encoding UTF-8 -cp "$android" -d "$out/api" \
    "$root/app/src/main/java/me/zhanghai/android/files/extensions/PluginScreen.java"
javac --release 8 -Xlint:-options -proc:none -encoding UTF-8 -cp "$android:$out/api" -d "$out/impl" \
    "$here"/src/me/zhanghai/android/files/keyattestation/*.java
java -Xmx400m -cp "$out/r8.jar" com.android.tools.r8.D8 --release --min-api 24 --lib "$android" \
    --classpath "$out/api" --output "$out/dex" $(find "$out/impl" -name '*.class' | LC_ALL=C sort)
python3 - "$out" <<'PY'
import hashlib, sys, zipfile
from pathlib import Path
out = Path(sys.argv[1])
# Not compressed, which depends on the machine: the plugin around it is.
with zipfile.ZipFile(out / "code.jar", "w", zipfile.ZIP_STORED) as jar:
    for file in sorted((out / "dex").glob("classes*.dex")):
        info = zipfile.ZipInfo(file.name, (1980, 1, 1, 0, 0, 0))
        info.create_system = 3
        info.external_attr = 0o100644 << 16
        jar.writestr(info, file.read_bytes())
data = (out / "code.jar").read_bytes()
print("code.jar", len(data), hashlib.sha256(data).hexdigest())
PY
