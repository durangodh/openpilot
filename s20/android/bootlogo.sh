#!/system/bin/sh
# Samsung boot screens: the bootloader draws JPEGs kept in the small "up_param" partition (SAMSUNG logo, warnings).
# Step 1 (this script, "list"): READ ONLY. Keeps a backup of the partition (the first one ever, never overwritten)
# and unpacks a copy so the pictures can be looked at. Nothing is written to the partition.
#   sh bootlogo.sh list        (run by autostart.sh cmdloop, word "bootlogo_list"; from SSH: s20bootlogo)
SHARE=/data/s20pilot/share
BK=/data/s20pilot/backup
OUT=$SHARE/bootlogo
ROOTFS=/data/s20pilot/rootfs

# Exynos phones keep the pictures in "up_param"; Snapdragon ones like this S20 FE 5G (SM-G781N) in "param", which
# may also hold bootloader settings: only ever read here
dev=""; name=""
for n in up_param param; do
  for d in /dev/block/by-name/$n /dev/block/bootdevice/by-name/$n; do [ -e $d ] && { dev=$d; name=$n; break 2; }; done
done
if [ -z "$dev" ]; then
  echo "no up_param / param partition found; partitions:"; ls /dev/block/by-name 2>/dev/null | tr '\n' ' '; echo
  exit 1
fi

case "$1" in
  list)
    echo "partition: $dev -> $(readlink -f $dev), $(blockdev --getsize64 $dev 2>/dev/null) bytes"
    mkdir -p $BK $OUT && chmod 700 $BK
    if [ ! -f $BK/$name.orig.img ]; then
      dd if=$dev of=$BK/$name.orig.img bs=1048576 2>/dev/null && echo "backup made: $BK/$name.orig.img"
    else
      echo "backup kept: $BK/$name.orig.img"
    fi
    echo "backup md5:  $(md5sum < $BK/$name.orig.img | cut -d' ' -f1)"
    echo "current md5: $(dd if=$dev bs=1048576 2>/dev/null | md5sum | cut -d' ' -f1)"
    # the shared folder gets a copy only of up_param (pictures); Snapdragon "param" holds the IMEI and serial number,
    # so its backup stays root-only in $BK
    rm -f $OUT/param.orig.img
    [ "$name" = up_param ] && cp -f $BK/$name.orig.img $OUT/$name.orig.img
    rm -rf $OUT/orig && mkdir -p $OUT/orig
    echo "format: $(dd if=$BK/$name.orig.img bs=1 skip=257 count=5 2>/dev/null | tr -cd 'a-z') (ustar = tar archive)"
    if tar -tf $BK/$name.orig.img > /dev/null 2>&1; then
      (cd $OUT/orig && tar -xf $BK/$name.orig.img 2>&1 | head -n 5)
      echo "---- files in $name (tar):"
      tar -tvf $BK/$name.orig.img 2>&1
    else
      echo "---- $name is not a tar archive: s20bootlogo looks for JPEG pictures inside it"
    fi
    if [ "$name" = param ]; then
      # Snapdragon: the pictures only, cut out by python in the chroot from the root-only backup streamed on stdin
      # (s20/tools/jpeg_cut.py writes JPEGs and picture names, never the rest of the partition)
      echo "---- pictures in param:"
      chroot $ROOTFS /usr/bin/env -i HOME=/root PATH=/usr/bin:/bin python3 /root/openpilot/s20/tools/jpeg_cut.py \
        /s20share/bootlogo/orig < $BK/$name.orig.img 2>&1 | tail -n 60
    fi
    # partitions (names only) that could hold boot pictures
    echo "---- partitions: $(ls /dev/block/by-name 2>/dev/null | tr '\n' ' ')"
    # Android's own charger screen (off-mode charging): its pictures and how this boot started
    echo "---- android charger: ro.bootmode=$(getprop ro.bootmode) ro.boot.mode=$(getprop ro.boot.mode) $(ls /system/bin/charger /vendor/bin/charger 2>/dev/null | tr '\n' ' ')"
    mkdir -p $OUT/orig/charger
    for d in /system/etc/res /system/system_ext/etc/res /product/etc/res /vendor/etc/res /odm/etc/res /res /system/core/res; do
      for f in $(find $d -path '*charger*' -type f 2>/dev/null); do
        echo "  $f ($(stat -c %s $f) bytes)"; cp -f $f $OUT/orig/charger/$(echo $f | tr '/' '_' | sed 's/^_//') 2>/dev/null
      done
    done
    # a copy of the pictures where the phone's gallery / file manager sees them
    mkdir -p /sdcard/Download/s20bootlogo && rm -f /sdcard/Download/s20bootlogo/*
    cp -f $OUT/orig/*.jpg $OUT/orig/*.png $OUT/orig/*.bmp $OUT/orig/charger/* /sdcard/Download/s20bootlogo/ 2>/dev/null
    echo "pictures also in Download/s20bootlogo: $(ls /sdcard/Download/s20bootlogo 2>/dev/null | wc -l) files"
    echo "$name" > $OUT/partition
    chmod -R a+rX $OUT; chmod 600 $BK/$name.orig.img
    ;;
  *) echo "usage: bootlogo.sh list"; exit 1 ;;
esac
