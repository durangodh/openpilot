#!/system/bin/sh
# Samsung boot screens: the bootloader draws JPEGs kept in the small "up_param" partition (SAMSUNG logo, warnings).
# Step 1 (this script, "list"): READ ONLY. Keeps a backup of the partition (the first one ever, never overwritten)
# and unpacks a copy so the pictures can be looked at. Nothing is written to the partition.
#   sh bootlogo.sh list        (run by autostart.sh cmdloop, word "bootlogo_list"; from SSH: s20bootlogo)
SHARE=/data/s20pilot/share
BK=/data/s20pilot/backup
OUT=$SHARE/bootlogo

dev=""
for d in /dev/block/by-name/up_param /dev/block/bootdevice/by-name/up_param; do [ -e $d ] && { dev=$d; break; }; done
[ -z "$dev" ] && dev=$(find /dev/block/platform -name up_param 2>/dev/null | head -n 1)
if [ -z "$dev" ]; then
  echo "no up_param partition found; partitions:"; ls /dev/block/by-name 2>/dev/null | tr '\n' ' '; echo
  exit 1
fi

case "$1" in
  list)
    echo "partition: $dev -> $(readlink -f $dev), $(blockdev --getsize64 $dev 2>/dev/null) bytes"
    mkdir -p $BK $OUT && chmod 700 $BK
    if [ ! -f $BK/up_param.orig.img ]; then
      dd if=$dev of=$BK/up_param.orig.img bs=1048576 2>/dev/null && echo "backup made: $BK/up_param.orig.img"
    else
      echo "backup kept: $BK/up_param.orig.img"
    fi
    echo "backup md5:  $(md5sum < $BK/up_param.orig.img | cut -d' ' -f1)"
    echo "current md5: $(dd if=$dev bs=1048576 2>/dev/null | md5sum | cut -d' ' -f1)"
    cp -f $BK/up_param.orig.img $OUT/up_param.orig.img
    rm -rf $OUT/orig && mkdir -p $OUT/orig
    (cd $OUT/orig && tar -xf $BK/up_param.orig.img 2>&1 | head -n 5)
    echo "---- files in up_param:"
    tar -tvf $BK/up_param.orig.img 2>&1
    chmod -R a+rX $OUT; chmod 644 $OUT/up_param.orig.img
    ;;
  *) echo "usage: bootlogo.sh list"; exit 1 ;;
esac
