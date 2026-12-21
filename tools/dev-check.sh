#!/usr/bin/env bash
# Compile and run every unit and fixture test without packaging or signing.
# Uses a Linux JDK from $JAVA_HOME/bin, or a Windows JDK through WSL interop when
# $JAVA_HOME/bin/javac.exe exists (classpath and paths are converted automatically).
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 or newer}"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK with platform android-35 and build-tools 35.0.0}"
platform="$ANDROID_HOME/platforms/android-35/android.jar"
lambda="$ANDROID_HOME/build-tools/35.0.0/core-lambda-stubs.jar"
[[ -f "$platform" && -f "$lambda" ]] || { echo "Missing android-35 platform or build-tools 35.0.0 under $ANDROID_HOME" >&2; exit 2; }
out="${OUT_DIR:-$PWD/build/dev}"
rm -rf "$out"; mkdir -p "$out/classes" "$out/tests"
compiler=("$JAVA_HOME/bin/javac"); runner=("$JAVA_HOME/bin/java")
sep=":"; cp() { local IFS=":"; echo "$*"; }; path() { echo "$1"; }
if [[ -x "$JAVA_HOME/bin/javac.exe" ]]; then
    compiler=("$JAVA_HOME/bin/javac.exe" -J-Duser.language=en); runner=("$JAVA_HOME/bin/java.exe")
    sep=";"
    cp() { local IFS=";"; local part; local joined=""; for part in "$@"; do joined+="${joined:+;}$(wslpath -w "$part")"; done; echo "$joined"; }
    path() { wslpath -w "$1"; }
fi
flags=(-encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$(cp "$platform" "$lambda")")
echo "==> compile production"
"${compiler[@]}" "${flags[@]}" -d "$(path "$out/classes")" app/src/main/java/com/dot/videopocket/*.java
echo "==> compile tests"
"${compiler[@]}" "${flags[@]}" -cp "$(cp "$out/classes")" -d "$(path "$out/tests")" tests/*Test.java
classpath="$(cp "$out/tests" "$out/classes" "$platform")"
status=0
for t in tests/*Test.java; do
    name="com.dot.videopocket.$(basename "$t" .java)"
    if ! "${runner[@]}" -cp "$classpath" "$name"; then echo "FAILED: $name" >&2; status=1; fi
done
echo "==> browser fixtures"
"${runner[@]}" -cp "$classpath" com.dot.videopocket.BrowserActionsTest --emit-script | node tests/browser-gesture.test.js || status=1
"${runner[@]}" -cp "$classpath" com.dot.videopocket.BrowserActionsTest --emit-script | node tests/page-player-fixture.test.js || status=1
"${runner[@]}" -cp "$classpath" com.dot.videopocket.BrowserActionsTest --emit-page-script | node tests/page-player-fixture.test.js || status=1
"${runner[@]}" -cp "$classpath" com.dot.videopocket.BrowserActionsTest --emit-offline-script | node tests/offline-grant.test.js || status=1
echo "==> HTTP fixtures"
node tests/episode-controls.test.js || status=1
node tests/first-party-fixture.test.js || status=1
exit $status
