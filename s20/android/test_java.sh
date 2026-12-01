#!/bin/bash
# Host tests of the camera bridge's plain-Java parts (frame copy, frame picking), on a PC JVM with android.jar stubs:
#   ANDROID_JAR=.../android-35/android.jar bash s20/android/test_java.sh
set -e
cd "$(dirname "$0")"
: "${ANDROID_JAR:?set ANDROID_JAR}"
out=$(mktemp -d)
javac --release 17 -nowarn -cp "$ANDROID_JAR" -d "$out" src/s20cam/*.java src/s20cam/hal/*.java $(find aidl/gen -name "*.java") test/s20cam/*.java 2>&1 | grep -v "^Note:" || true
# java.nio.Buffer.address (RingWriter.address) is closed to reflection on a PC JVM unless opened
for t in RingWriterTest PairPickerTest MetadataTest; do
  java --add-opens java.base/java.nio=ALL-UNNAMED -cp "$out:$ANDROID_JAR" s20cam.$t
done
rm -rf "$out"
