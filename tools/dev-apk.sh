#!/usr/bin/env bash
# Build a debug-signed QA APK with the same javac + d8 + aapt2 pipeline as build.sh, for device testing.
# Never for distribution: it is signed with the local Android debug keystore.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 or newer}"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK with platform android-35 and build-tools 35.0.0}"
bt="$ANDROID_HOME/build-tools/35.0.0"; platform="$ANDROID_HOME/platforms/android-35/android.jar"
lambda="$bt/core-lambda-stubs.jar"
[[ -f "$platform" && -f "$lambda" && -f "$bt/d8.bat" || -x "$bt/d8" ]] || { echo "Missing SDK pieces under $ANDROID_HOME" >&2; exit 2; }
# The file may carry CRLF endings on Windows checkouts.
source <(tr -d '\r' < release.properties)
out="${OUT_DIR:-$PWD/build/qa}"; rm -rf "$out"; mkdir -p "$out/classes" "$out/dex"
# Native build tools cannot open paths with non-ASCII user directories; copy the jars next to the output.
cp -f "$platform" "$out/android.jar"; cp -f "$lambda" "$out/core-lambda-stubs.jar"; platform="$out/android.jar"; lambda="$out/core-lambda-stubs.jar"
win=false
if [[ -x "$JAVA_HOME/bin/javac.exe" ]]; then win=true; fi
wp() { if $win; then wslpath -w "$1"; else echo "$1"; fi; }
cpw() { if $win; then local IFS=";"; local p; local j=""; for p in "$@"; do j+="${j:+;}$(wslpath -w "$p")"; done; echo "$j"; else local IFS=":"; echo "$*"; fi; }
javac=("$JAVA_HOME/bin/javac" -J-Duser.language=en); java=("$JAVA_HOME/bin/java")
d8=("$java" -cp "$bt/lib/d8.jar" com.android.tools.r8.D8); aapt2=("$bt/aapt2"); zipalign=("$bt/zipalign"); apksigner=("$java" -jar "$bt/lib/apksigner.jar")
if $win; then
    javac=("$JAVA_HOME/bin/javac.exe" -J-Duser.language=en); java=("$JAVA_HOME/bin/java.exe")
    d8=("${java[@]}" -cp "$(wslpath -w "$bt/lib/d8.jar")" com.android.tools.r8.D8)
    aapt2=("$bt/aapt2.exe"); zipalign=("$bt/zipalign.exe")
    apksigner=("${java[@]}" -jar "$(wslpath -w "$bt/lib/apksigner.jar")")
fi
echo "==> compile"
"${javac[@]}" -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$(cpw "$platform" "$lambda")" -d "$(wp "$out/classes")" app/src/main/java/com/dot/videopocket/*.java
echo "==> dex"
classes=(); for f in "$out"/classes/com/dot/videopocket/*.class; do classes+=("$(wp "$f")"); done
"${d8[@]}" --min-api 29 --lib "$(wp "$platform")" --output "$(wp "$out/dex")" "${classes[@]}"
echo "==> package"
sed -e "1s|<manifest |<manifest package=\"$applicationId\" |" -e "s|\${applicationId}|$applicationId|g" app/src/main/AndroidManifest.xml > "$out/AndroidManifest.xml"
"${aapt2[@]}" compile --dir "$(wp "$PWD/app/src/main/res")" -o "$(wp "$out/resources.zip")"
"${aapt2[@]}" link -I "$(wp "$platform")" --manifest "$(wp "$out/AndroidManifest.xml")" --min-sdk-version 29 --target-sdk-version 35 --version-code "$versionCode" --version-name "$versionName" -0 mp4 -A "$(wp "$PWD/app/src/main/assets")" -o "$(wp "$out/base.apk")" "$(wp "$out/resources.zip")"
python3 - "$out" <<'PY'
import sys, zipfile
out = sys.argv[1]
with zipfile.ZipFile(out + "/base.apk", "a", zipfile.ZIP_STORED) as apk:
    apk.write(out + "/dex/classes.dex", "classes.dex")
PY
"${zipalign[@]}" -f 4 "$(wp "$out/base.apk")" "$(wp "$out/aligned.apk")"
keystore="${KEYSTORE:-}"
if [[ -z "$keystore" ]]; then
    if [[ -f "$HOME/.android/debug.keystore" ]]; then keystore="$HOME/.android/debug.keystore"
    else keystore="$(ls /mnt/c/Users/*/.android/debug.keystore 2>/dev/null | head -n 1)"; fi
fi
[[ -n "$keystore" && -f "$keystore" ]] || { echo "Debug keystore not found (set KEYSTORE)" >&2; exit 2; }
if $win && [[ "$keystore" == /mnt/* ]]; then keystore="$(wslpath -w "$keystore")"; fi
apk="$out/VideoPocket-v$versionName-qa.apk"
# WSL only forwards environment variables to Windows processes that WSLENV lists.
KEYSTORE_PASSWORD="${KEYSTORE_PASSWORD:-android}" KEY_PASSWORD="${KEY_PASSWORD:-android}" WSLENV="${WSLENV:+$WSLENV:}KEYSTORE_PASSWORD:KEY_PASSWORD" "${apksigner[@]}" sign --ks "$keystore" --ks-key-alias "${KEY_ALIAS:-androiddebugkey}" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEYSTORE_PASSWORD --out "$(wp "$apk")" "$(wp "$out/aligned.apk")"
"${apksigner[@]}" verify --min-sdk-version 29 "$(wp "$apk")" && echo "signature OK"
"${aapt2[@]}" dump badging "$(wp "$apk")" | grep -E '^(package:|sdkVersion:|targetSdkVersion:)'
ls -la "$apk"
