#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_JAR:?Point ANDROID_JAR at Android SDK platform 35 android.jar}"
: "${BUILD_TOOLS:?Point BUILD_TOOLS at Android SDK Build Tools 35.0.0}"
: "${KEYSTORE:?Point KEYSTORE at the dedicated signing keystore}"
: "${KEYSTORE_PASSWORD:?Set the keystore password in the environment}"
export KEYSTORE_PASSWORD
KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"; export KEY_PASSWORD
# release.properties is trusted source code, never read from the network at run time.
source release.properties
[[ "$applicationId" =~ ^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+$ ]]
[[ "$versionCode" =~ ^[1-9][0-9]{0,8}$ ]]
[[ "$versionName" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]
out="${OUT_DIR:-$PWD/build/release}"; mkdir -p "$out"; out="$(cd "$out" && pwd)"
work="$(mktemp -d "$out/.build.XXXXXXXX")"; trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/tests" "$work/dex"
src="$PWD/app/src/main"; bt="$(cd "$BUILD_TOOLS" && pwd)"
ANDROID_JAR="$(realpath "$ANDROID_JAR")"; KEYSTORE="$(realpath "$KEYSTORE")"
if [[ -n "${ECJ_JAR:-}" ]]; then compiler=(java -jar "$ECJ_JAR" -source 8 -target 8); else compiler=(javac -source 8 -target 8); fi
"${compiler[@]}" -encoding UTF-8 -bootclasspath "$ANDROID_JAR:$bt/core-lambda-stubs.jar" -d "$work/classes" "$src"/java/com/dot/videopocket/*.java
"${compiler[@]}" -encoding UTF-8 -bootclasspath "$ANDROID_JAR:$bt/core-lambda-stubs.jar" -cp "$work/classes" -d "$work/tests" tests/*Test.java
test_cp="$work/tests:$work/classes:$ANDROID_JAR"
for f in tests/*Test.java; do java -cp "$test_cp" "com.dot.videopocket.$(basename "$f" .java)"; done
java -cp "$test_cp" com.dot.videopocket.BrowserActionsTest --emit-script | node tests/browser-gesture.test.js
java -cp "$test_cp" com.dot.videopocket.BrowserActionsTest --emit-script | node tests/page-player-fixture.test.js
java -cp "$test_cp" com.dot.videopocket.BrowserActionsTest --emit-page-script | node tests/page-player-fixture.test.js
java -cp "$test_cp" com.dot.videopocket.BrowserActionsTest --emit-offline-script | node tests/offline-grant.test.js
node tests/episode-controls.test.js
node tests/first-party-fixture.test.js
"$bt/d8" --min-api 29 --lib "$ANDROID_JAR" --output "$work/dex" "$work"/classes/com/dot/videopocket/*.class
sed -e "1s|<manifest |<manifest package=\"$applicationId\" |" \
    -e "s|\${applicationId}|$applicationId|g" "$src/AndroidManifest.xml" > "$work/AndroidManifest.xml"
"$bt/aapt2" compile --dir "$src/res" -o "$work/resources.zip"
"$bt/aapt2" link -I "$ANDROID_JAR" --manifest "$work/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code "$versionCode" --version-name "$versionName" -0 mp4 -A "$src/assets" -o "$work/base.apk" "$work/resources.zip"
(cd "$work/dex"; zip -q -0 "$work/base.apk" classes.dex)
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
apk="$out/VideoPocket-v$versionName.apk"
"$bt/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "${KEY_ALIAS:-videopocket}" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD --out "$apk" "$work/aligned.apk"
"$bt/apksigner" verify --min-sdk-version 29 --verbose --print-certs "$apk"
"$bt/zipalign" -c 4 "$apk"
"$bt/aapt2" dump badging "$apk" | grep -E '^(package:|sdkVersion:|targetSdkVersion:|launchable-activity:)'
python3 tools/release_metadata.py "v$versionName" "$versionCode" "$apk" "$out/update.json"
