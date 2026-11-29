#!/system/bin/sh
# Samsung boot screens: the bootloader draws JPEGs kept in the small "up_param" partition (SAMSUNG logo, warnings).
# Step 1 (this script, "list"): READ ONLY. Keeps a backup of the partition (the first one ever, never overwritten)
# and unpacks a copy so the pictures can be looked at. Nothing is written to the partition.
#   sh bootlogo.sh list        (run by autostart.sh cmdloop, word "bootlogo_list"; from SSH: s20bootlogo)
SHARE=/data/s20pilot/share
BK=/data/s20pilot/backup
OUT=$SHARE/bootlogo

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
    echo "$name" > $OUT/partition
    chmod -R a+rX $OUT; chmod 600 $BK/$name.orig.img
    ;;
  scan)
    # copies of the partitions that could hold the boot pictures on a Snapdragon Samsung, for s20bootlogo scan to
    # look into (read only). Partitions with keys or device identifiers are never read: efs, sec_efs, keydata,
    # keyrefuge, keystore, param, persist, persistent, modem*, fsg, fsc, modemst*, mdm*, metadata, userdata, ...
    S=$OUT/scan; rm -rf $S; mkdir -p $S
    for n in abl xbl xbl_config steady dpo multiimgoem multiimgqti toolsfv apdp aop devcfg hyp tz uefisecapp qupfw \
             bksecapp storsec spunvm imagefv logfs dtbo vbmeta_samsung prism optics omr pad; do
      d=/dev/block/by-name/$n
      [ -e $d ] || continue
      sz=$(blockdev --getsize64 $d 2>/dev/null || echo 0)
      [ "$sz" -gt 0 ] && [ "$sz" -le 67108864 ] || { echo "$n: skipped ($sz bytes)"; continue; }
      dd if=$d of=$S/$n.img bs=1048576 2>/dev/null && echo "$n: $sz bytes"
    done
    chmod -R a+rX $S
    ;;
  *) echo "usage: bootlogo.sh list|scan"; exit 1 ;;
esac
