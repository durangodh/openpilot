#!/system/bin/sh
# Can the S20 FE stream two cameras at once (main + ultra-wide, like a comma)? Run as root (autostart.sh cmdloop,
# word "camdiag", for `s20camdiag` in SSH). Reads the camera HAL's settings, then stops the camera bridge for about
# 20 s to open camera 0 and 2 together (both orders) and starts openpilot again. Changes nothing on the phone.
S20=/data/s20pilot/rootfs/root/openpilot/s20
echo "==== camera properties"
getprop | grep -iE "camera|camx|multicam|dualcam" | grep -viE "fingerprint|build" | head -60
echo "==== vendor camera config files"
ls -la /vendor/etc/camera/ 2>&1 | head -40
for f in /vendor/etc/camera/camxoverridesettings.txt /data/vendor/camera/camxoverridesettings.txt; do
  [ -f $f ] && { echo "---- $f"; head -50 $f; }
done
echo "==== camera service: devices, resource cost, conflicts"
dumpsys media.camera 2>/dev/null | grep -iE "maps to|static information|Resource Cost|Conflicting|Physical camera|Number of camera|Concurrent" | head -40
echo "==== camera HAL settings about several cameras at once (names only)"
for l in $(ls /vendor/lib64/hw/camera.qcom.so /vendor/lib64/hw/com.qti.chi.override.so /vendor/lib64/camera/components/*.so 2>/dev/null | head -40); do
  strings $l 2>/dev/null | grep -iE "multicam|multi_cam|concurrent|maxcamera|max_camera|dualcam|numcameras|simultaneous" | sort -u | head -15 | sed "s|^|$(basename $l): |"
done 2>/dev/null | head -20
echo "==== open two cameras at once (camera bridge stopped meanwhile)"
pkill -f "s20cam.Main auto" 2>/dev/null; sleep 1
[ -f /data/s20pilot/run/camloop.pid ] && kill "$(cat /data/s20pilot/run/camloop.pid)" 2>/dev/null
pkill -f "s20cam.Main" 2>/dev/null; sleep 2
for pair in "a=0 b=2" "a=2 b=0" "phys=52" "phys=0" "phys=2"; do
  echo "---- $pair"
  sh $S20/android/s20cam.sh dual $pair secs=4 2>&1 | grep -vE "^[[:space:]]*at |WARN sensorservice" | tail -20
  sleep 2
done
echo "==== done: openpilot starts again"
setsid sh -c "sleep 3; sh $S20/android/autostart.sh restart" >> /data/s20pilot/share/log/autostart.log 2>&1 &
