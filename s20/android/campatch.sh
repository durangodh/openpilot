#!/system/bin/sh
# Two cameras at once: the camera service (cameraserver, Android 16 links the service into it) allows a total
# "resource cost" of 100 and every S20 FE camera costs 100, so it refuses the second camera ("rejected (existing
# client(s) with higher priority)", s20camdiag). This lays a copy with the limit at 300 over /system/bin/cameraserver
# (a bind mount, nothing on /system changes) and restarts the camera service. A reboot or "off" undoes it.
#   sh campatch.sh on | off | status
# Only for the build it was made from (LineageOS 23 r8q 20261114): the program's sha256 and the 4 bytes at the patch
# place are checked first. The patch: CameraClientManager::CameraClientManager() "mov w8, #100" (mMaxCost) at file
# offset 0xc1fac -> "mov w8, #300".
SYS=/system/bin/cameraserver
OUT=/data/s20pilot/cameraserver.s20
SHA=bd9871b0802b526c1ed101e02845829a1abb091a8ef84cbd188ef701c9320b2b
OFF=$((0xc1fac))
ns() { if command -v nsenter > /dev/null; then nsenter -t 1 -m -- "$@"; else "$@"; fi; }  # init's mount namespace
bytes() { dd if="$1" bs=1 skip=$OFF count=4 2>/dev/null | od -An -tx1 | tr -d ' \n'; }
mounted() { ns grep -q " /system/bin/cameraserver " /proc/self/mountinfo 2>/dev/null; }
restart() {
  setprop ctl.restart cameraserver 2>/dev/null || { stop cameraserver; start cameraserver; }
  for i in 1 2 3 4 5 6 7 8 9 10; do sleep 1; pidof cameraserver > /dev/null && break; done
  sleep 2
}
status() {
  pid=$(pidof cameraserver | cut -d' ' -f1)
  echo "cameraserver pid ${pid:-none}, running program's limit bytes: $( [ -n "$pid" ] && bytes /proc/$pid/exe ) (880c8052 = 100, 88258052 = 300)"
  mounted && echo "patched copy laid over $SYS: yes" || echo "patched copy laid over $SYS: no"
  dumpsys media.camera 2>/dev/null | grep -iE "Resource cost" | sort | uniq -c
}
case "$1" in
  on)
    if mounted; then echo "already on"; status; exit 0; fi
    sha=$(ns sha256sum $SYS | cut -d' ' -f1)
    b=$(ns cat $SYS | dd bs=1 skip=$OFF count=4 2>/dev/null | od -An -tx1 | tr -d ' \n')
    echo "cameraserver sha256 $sha, bytes at the patch place $b"
    [ "$b" = "880c8052" ] || { echo "FAIL: not the expected instruction there (another build?): nothing changed"; exit 1; }
    [ "$sha" = "$SHA" ] || echo "WARN: another build than the one checked, but the instruction is the same: going on"
    ns cat $SYS > $OUT || { echo "FAIL: copy"; exit 1; }
    printf '\210\045\200\122' | dd of=$OUT bs=1 seek=$OFF count=4 conv=notrunc 2>/dev/null
    [ "$(bytes $OUT)" = "88258052" ] || { echo "FAIL: patch not written"; rm -f $OUT; exit 1; }
    chown root:shell $OUT; chmod 755 $OUT
    ctx=$(ls -Z $SYS | cut -d' ' -f1); chcon "$ctx" $OUT || chcon u:object_r:cameraserver_exec:s0 $OUT
    echo "label $(ls -Z $OUT | cut -d' ' -f1)"
    ns mount -o bind,ro $OUT $SYS || { echo "FAIL: mount"; exit 1; }
    restart
    pidof cameraserver > /dev/null || { echo "FAIL: cameraserver did not come back: undoing"; ns umount $SYS; restart; status; exit 1; }
    echo "on: camera service limit 300 (until reboot or 'off')"; status ;;
  off)
    mounted && ns umount $SYS
    restart; echo "off: original camera service"; status ;;
  status) status ;;
  *) echo "usage: campatch.sh on|off|status"; exit 1 ;;
esac
