#!/bin/bash
# Java for the camera HAL's stable AIDL interfaces (s20cam/hal: the direct camera HAL bridge). The .aidl files in src
# are AOSP's frozen versions (hardware/interfaces aidl_api, android14-release: camera.provider 1, camera.device 1,
# camera.common 1, camera.metadata 1, common 2, common.fmq 1, graphics.common 4; Apache 2.0, headers kept).
#   AIDL=.../build-tools/aidl bash s20/android/aidl/gen.sh     (output: gen/, committed, so build.sh needs no aidl)
# The SDK's android.jar has no hidden APIs, so two calls the generated code makes are patched: Parcelable.getStability()
# (kept as a plain method, the VINTF value written out) and Binder.markVintfStability() (through s20cam.hal.Hidden).
set -e
cd "$(dirname "$0")"
: "${AIDL:?set AIDL to build-tools/aidl}"
rm -rf gen && mkdir gen
J="--lang=java --structured --stability=vintf --min_sdk_version=30 -I src -o gen"
$AIDL $J --version=1 --hash=ef5889d8da1473ff5dfc481b9ce32a3f173ea048 $(find src/android/hardware/camera/device -name '*.aidl')
$AIDL $J --version=1 --hash=5904a53ea55472ca9b45b731cb148c65d1090ba5 $(find src/android/hardware/camera/provider -name '*.aidl')
$AIDL $J $(find src/android/hardware/camera/common src/android/hardware/camera/metadata src/android/hardware/common src/android/hardware/graphics -name '*.aidl')
find gen -name '*.java' | xargs sed -i \
  -e '/@Override/{N;s/@Override\n\( *public final int getStability()\)/\1/}' \
  -e 's/android\.os\.Parcelable\.PARCELABLE_STABILITY_VINTF/0x3f \/* PARCELABLE_STABILITY_VINTF (hidden) *\//' \
  -e 's/this\.markVintfStability();/s20cam.hal.Hidden.markVintfStability(this);/'
echo "generated $(find gen -name '*.java' | wc -l) files"
