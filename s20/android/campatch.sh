#!/system/bin/sh
# Two cameras at once: the camera service (cameraserver, Android 16 links the service into it) allows a total
# "resource cost" of 100 and every S20 FE camera costs 100, so it refuses the second camera ("rejected (existing
# client(s) with higher priority)", s20camdiag). This lays a copy with the limit at 300 over /system/bin/cameraserver
# (a bind mount, nothing on /system changes) and restarts the camera service. A reboot or "off" undoes it.
#   sh campatch.sh on | off | status | ensure (on unless it already is)
# Only for the build it was made from (LineageOS 23 r8q 20261114): the program's sha256 and the bytes at the patch
# places are checked first. Two patches (with only the first the service still refused: the HAL also lists the
# cameras as conflicting):
#   0xc1fac CameraClientManager::CameraClientManager()  "mov w8, #100" (mMaxCost)  -> "mov w8, #300"
#   0xf8ae8 ClientDescriptor::isConflicting()  "b.eq not-conflicting" after the same-camera check, before the HAL's
#           conflicting-devices set -> "b not-conflicting": only the same camera twice conflicts
SYS=/system/bin/cameraserver
OUT=/data/s20pilot/cameraserver.s20
SHA=bd9871b0802b526c1ed101e02845829a1abb091a8ef84cbd188ef701c9320b2b
OFF=$((0xc1fac))
OFF2=$((0xf8ae8))
ns() { if command -v nsenter > /dev/null; then nsenter -t 1 -m -- "$@"; else "$@"; fi; }  # init's mount namespace
bytes() { dd if="$1" bs=1 skip=${2:-$OFF} count=4 2>/dev/null | od -An -tx1 | tr -d ' \n'; }
mounted() { ns grep -q " /system/bin/cameraserver " /proc/self/mountinfo 2>/dev/null; }
# take the copy off: the running camera service keeps it busy, so stop that first (lazy unmount as a last resort)
unmount() {
  stop cameraserver 2>/dev/null; sleep 1
  ns umount $SYS 2>/dev/null || ns umount -l $SYS
}
restart() {
  setprop ctl.restart cameraserver 2>/dev/null || { stop cameraserver; start cameraserver; }
  for i in 1 2 3 4 5 6 7 8 9 10; do sleep 1; pidof cameraserver > /dev/null && break; done
  sleep 2
}
status() {
  pid=$(pidof cameraserver | cut -d' ' -f1)
  echo "cameraserver pid ${pid:-none}, running program: limit $( [ -n "$pid" ] && bytes /proc/$pid/exe ) (880c8052 = 100, 88258052 = 300), conflicts $( [ -n "$pid" ] && bytes /proc/$pid/exe $OFF2 ) (c0040054 = HAL's list, 26000014 = ignored)"
  mounted && echo "patched copy laid over $SYS: yes" || echo "patched copy laid over $SYS: no"
  dumpsys media.camera 2>/dev/null | grep -A4 -E "static information" | grep -vE "^--|android.lens|\[5898" | head -40
}
case "$1" in
  on)
    mounted && { echo "an earlier copy is on: taking it off first"; unmount; }
    mounted && { echo "FAIL: the earlier copy is still on: nothing changed"; restart; exit 1; }
    sha=$(ns sha256sum $SYS | cut -d' ' -f1)
    ns cat $SYS > $OUT.orig
    b=$(bytes $OUT.orig); b2=$(bytes $OUT.orig $OFF2)
    echo "cameraserver sha256 $sha, bytes at the patch places $b $b2"
    [ "$b" = "880c8052" ] && [ "$b2" = "c0040054" ] || { echo "FAIL: not the expected instructions there (another build?): nothing changed"; rm -f $OUT.orig; restart; exit 1; }
    [ "$sha" = "$SHA" ] || echo "WARN: another build than the one checked, but the instruction is the same: going on"
    mv -f $OUT.orig $OUT
    printf '\210\045\200\122' | dd of=$OUT bs=1 seek=$OFF count=4 conv=notrunc 2>/dev/null
    printf '\046\000\000\024' | dd of=$OUT bs=1 seek=$OFF2 count=4 conv=notrunc 2>/dev/null
    [ "$(bytes $OUT)" = "88258052" ] && [ "$(bytes $OUT $OFF2)" = "26000014" ] || { echo "FAIL: patch not written: nothing changed"; rm -f $OUT; restart; exit 1; }
    chown root:shell $OUT; chmod 755 $OUT
    ctx=$(ls -Z $SYS | cut -d' ' -f1); chcon "$ctx" $OUT || chcon u:object_r:cameraserver_exec:s0 $OUT
    echo "label $(ls -Z $OUT | cut -d' ' -f1)"
    ns mount -o bind,ro $OUT $SYS || { echo "FAIL: mount"; exit 1; }
    restart
    pidof cameraserver > /dev/null || { echo "FAIL: cameraserver did not come back: undoing"; unmount; restart; status; exit 1; }
    echo "on: camera service limit 300, the HAL's conflict list ignored (until reboot or 'off')"; status ;;
  off)
    mounted && unmount
    restart; echo "off: original camera service"; status ;;
  status) status ;;
  ensure)  # on unless the RUNNING camera service already has both patches (a mounted copy alone is not enough)
    pid=$(pidof cameraserver | cut -d' ' -f1)
    [ -n "$pid" ] && [ "$(bytes /proc/$pid/exe)" = "88258052" ] && [ "$(bytes /proc/$pid/exe $OFF2)" = "26000014" ] && exit 0
    echo "camera service not patched (pid ${pid:-none}): patching"; sh "$0" on ;;
  *) echo "usage: campatch.sh on|off|status"; exit 1 ;;
esac
