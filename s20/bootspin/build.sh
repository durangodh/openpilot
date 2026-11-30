#!/bin/bash
# s20spin for the phone: a static arm64 binary (it runs from the boot ramdisk before /system is there), plus its
# pictures. Here (cross: gcc-aarch64-linux-gnu, libc6-dev-arm64-cross) or in the phone's chroot (native gcc).
set -e
cd "$(dirname "$0")"
python3 make_assets.py 2>/dev/null || echo "make_assets.py needs Pillow: s20spin.dat kept"
CC=gcc; [ "$(uname -m)" = aarch64 ] || CC=aarch64-linux-gnu-gcc
$CC -O2 -Wall -static -I/usr/include/drm -idirafter /usr/include -o s20spin s20spin.c -lm
echo "built $(pwd)/s20spin ($(stat -c %s s20spin) bytes), s20spin.dat ($(stat -c %s s20spin.dat) bytes)"
