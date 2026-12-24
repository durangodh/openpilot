#!/bin/bash
# Usage: ANDROID_JAR=<API 10 android.jar> BUILD_TOOLS=<build-tools 30.0.3> R8_JAR=<r8-8.2.42.jar> KEYSTORE=<file> KEYSTORE_PASS=<pass> build.sh <out.apk>
# Android 2.3.4 only takes v1 (JAR) signatures with SHA-1 digests: keep --min-sdk-version 10.
# The d8 of build-tools 30 fails on classes from JDK 21, hence the separate r8.jar.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "$1")
w=$(mktemp -d)
trap 'rm -rf "$w"' EXIT
mkdir -p "$w/test" "$w/stubs" "$w/app"
javac -encoding UTF-8 -d "$w/test" "$here"/src/ai/comma/dh8aahud/{HudFrame,Guidance}.java "$here/tests/GuidanceCheck.java"
java -cp "$w/test" ai.comma.dh8aahud.GuidanceCheck
opts=(-encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR")
javac "${opts[@]}" -d "$w/stubs" "$here/stubs/com/hkmc/cluster/NavigationCluster.java"
javac "${opts[@]}" -cp "$w/stubs" -d "$w/app" "$here"/src/ai/comma/dh8aahud/*.java
java -cp "$R8_JAR" com.android.tools.r8.D8 --min-api 10 --lib "$ANDROID_JAR" --classpath "$w/stubs" --output "$w" $(find "$w/app" -name '*.class')
"$BUILD_TOOLS/aapt" package -f -M "$here/AndroidManifest.xml" -I "$ANDROID_JAR" -F "$w/u.apk"
(cd "$w" && "$BUILD_TOOLS/aapt" add u.apk classes.dex >/dev/null)
"$BUILD_TOOLS/zipalign" -f 4 "$w/u.apk" "$w/a.apk"
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYSTORE_PASS" --min-sdk-version 10 \
  --v2-signing-enabled false --v3-signing-enabled false --out "$out" "$w/a.apk"
"$BUILD_TOOLS/apksigner" verify --verbose --min-sdk-version 10 --max-sdk-version 10 "$out"
