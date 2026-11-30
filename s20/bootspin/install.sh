#!/system/bin/sh
# The early boot screen (s20spin: GENESIS logo + spinner from the kernel's first seconds until /data is mounted) in
# the Magisk-patched boot image. Android side, root (autostart.sh cmdloop words bootspin_install / bootspin_remove /
# bootspin_status, `s20bootspin` from SSH):
#   sh install.sh install   boot -> backup (first time only) -> magiskboot unpack -> overlay.d/{s20spin.rc,
#                           sbin/s20spin, sbin/s20spin.dat} -> repack -> size check -> write -> read back and compare
#   sh install.sh remove    the same, taking the three files out again (works after a Magisk update too)
#   sh install.sh status    what the boot image has, and what s20spin logged this boot
# Only the ramdisk's overlay.d changes; the kernel, the rest of the ramdisk and every other partition stay as they
# are. If the phone does not come up, Lineage recovery -> adb shell: dd if=<backup> of=/dev/block/by-name/boot
S20=${S20:-/data/s20pilot/rootfs/root/openpilot/s20}
BK=${BK:-/data/s20pilot/backup}
W=${W:-/data/s20pilot/run/bootspin}
MB=${MB:-/data/adb/magisk/magiskboot}
BOOT=${BOOT:-/dev/block/by-name/boot}
F="overlay.d/s20spin.rc overlay.d/sbin/s20spin overlay.d/sbin/s20spin.dat"

fail() { echo "FAIL: $*"; exit 1; }

unpack() {
  [ -x $MB ] || fail "no $MB (Magisk)"
  [ -e $BOOT ] || fail "no $BOOT"
  rm -rf $W && mkdir -p $W $BK && chmod 700 $BK && cd $W || fail "work dir"
  dd if=$BOOT of=boot.img bs=1048576 2>/dev/null || fail "read boot"
  echo "boot: $(readlink -f $BOOT), $(blockdev --getsize64 $BOOT) bytes, md5 $(md5sum < boot.img | cut -d' ' -f1)"
  $MB unpack boot.img > unpack.log 2>&1 || { cat unpack.log; fail "magiskboot unpack"; }
  [ -f ramdisk.cpio ] || fail "boot image has no ramdisk"
}

write_back() {
  $MB repack boot.img new-boot.img > repack.log 2>&1 || { cat repack.log; fail "magiskboot repack"; }
  size=$(stat -c %s new-boot.img); part=$(blockdev --getsize64 $BOOT)
  [ "$size" -le "$part" ] || fail "new image $size bytes > partition $part"
  dd if=new-boot.img of=$BOOT bs=1048576 conv=fsync 2>/dev/null || fail "write boot (restore: dd if=$BK/boot.before_s20spin.img of=$BOOT)"
  sync
  a=$(md5sum < new-boot.img | cut -d' ' -f1)
  b=$(dd if=$BOOT bs=1048576 2>/dev/null | head -c $size | md5sum | cut -d' ' -f1)
  [ "$a" = "$b" ] || fail "read-back differs ($a / $b): restore with dd if=$BK/boot.before_s20spin.img of=$BOOT"
  echo "written ($size bytes, md5 $a); active from the next boot"
}

has() { $MB cpio ramdisk.cpio "exists $1" > /dev/null 2>&1; }

case "$1" in
  install)
    for f in s20spin s20spin.dat s20spin.rc; do [ -f $S20/bootspin/$f ] || fail "missing $S20/bootspin/$f"; done
    unpack
    if [ ! -f $BK/boot.before_s20spin.img ]; then
      cp boot.img $BK/boot.before_s20spin.img && chmod 600 $BK/boot.before_s20spin.img
      echo "backup: $BK/boot.before_s20spin.img"
    else
      echo "backup kept: $BK/boot.before_s20spin.img"
    fi
    # one argument per magiskboot command, built with set -- (no IFS splitting: Android's mksh keeps empty fields)
    set --
    has overlay.d || set -- "$@" "mkdir 750 overlay.d"
    has overlay.d/sbin || set -- "$@" "mkdir 750 overlay.d/sbin"
    set -- "$@" "add 644 overlay.d/s20spin.rc $S20/bootspin/s20spin.rc" \
      "add 755 overlay.d/sbin/s20spin $S20/bootspin/s20spin" "add 644 overlay.d/sbin/s20spin.dat $S20/bootspin/s20spin.dat"
    $MB cpio ramdisk.cpio "$@" || fail "magiskboot cpio"
    for f in $F; do has $f || fail "$f not in the new ramdisk"; done
    write_back ;;
  remove)
    unpack
    set --
    for f in $F; do has $f && set -- "$@" "rm $f"; done
    [ $# -eq 0 ] && { echo "s20spin is not in the boot image"; exit 0; }
    $MB cpio ramdisk.cpio "$@" || fail "magiskboot cpio"
    write_back ;;
  status)
    unpack
    for f in $F; do has $f && echo "in boot: $f" || echo "not in boot: $f"; done
    echo "---- this boot (s20spin's log, s after the kernel started):"; cat /dev/s20spin.log 2>/dev/null || echo "  (none)"
    dmesg 2>/dev/null | grep "s20spin'" | tail -n 3
    echo "---- Magisk modules with a boot animation (the last step of the boot screens):"
    for m in /data/adb/modules/*; do
      z=$(find $m/system -name 'bootanimation*.zip' 2>/dev/null | head -n 1)
      [ -n "$z" ] && echo "  $(basename $m)$([ -f $m/disable ] && echo ' (off)'): ${z#$m}"
    done ;;
  *) echo "usage: install.sh install|remove|status"; exit 1 ;;
esac
