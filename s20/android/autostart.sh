#!/system/bin/sh
# openpilot starts by itself when the phone boots, like a comma 3: boot logo -> spinner -> offroad home screen -> driving.
# Run as root on the phone. From the PC:
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh install"   once: autostart, boot logo, home app
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh status"    is it running? last log lines
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh update"    git pull + install + restart
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh restart"   after git pull
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh mode demo" test the screen without a panda
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh mode manager"  normal (default)
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh stop"      stop until the next boot
#   adb shell su -c "sh /data/s20pilot/rootfs/root/openpilot/s20/android/autostart.sh uninstall" back to a normal phone
#
# At boot (Magisk /data/adb/service.d) "start" runs openpilot in the chroot (s20/launch_s20.sh, restarted if it dies),
# the s20 openpilot app (the home screen) and, like comma devices, the camera bridge and full GPU/CPU speed only while
# driving (powerloop); offroad the camera is off and the phone saves power.
# Logs: /data/s20pilot/share/log/{autostart,s20cam,openpilot}.log

ROOTFS=/data/s20pilot/rootfs
OP=$ROOTFS/root/openpilot
S20=$OP/s20
SELF=$S20/android/autostart.sh
RUN=/data/s20pilot/run
RUN_CMD=/data/s20pilot/share/rootcmd
SHARE=/data/s20pilot/share

# openpilot's params (openpilot runs as "pc" in the chroot: /root/.comma/params/d). "d" is a symlink whose target is a
# path inside the chroot, so from Android it has to be resolved under $ROOTFS (opening it directly gives Permission denied)
param() {
  d=$(readlink $ROOTFS/root/.comma/params/d 2>/dev/null)
  case "$d" in
    /*) d=$ROOTFS$d ;;
    "") d=$ROOTFS/root/.comma/params/d ;;
    *) d=$ROOTFS/root/.comma/params/$d ;;
  esac
  cat "$d/$1" 2>/dev/null
}
LOG=/data/s20pilot/share/log
MODE_FILE=/data/s20pilot/autostart.mode
SVC=/data/adb/service.d/s20pilot.sh
PFD=/data/adb/post-fs-data.d/s20pilot.sh  # the early start (as soon as /data is up); SVC stays as the fallback
MOD=/data/adb/modules/s20bootanim
PKG=ai.s20.ui
mkdir -p $RUN $LOG /data/s20pilot/share
chmod 777 /data/s20pilot/share; chmod 755 $LOG

say() { echo "[autostart $(date +%T)] $*"; }
ARGS="$*"  # how this copy of the script was called (stop() records it: who stopped openpilot)

rotate() {  # rotate <file>: keep one old copy above 2 MB
  [ -f "$1" ] && [ "$(stat -c %s "$1" 2>/dev/null || echo 0)" -gt 2000000 ] && mv -f "$1" "$1.1"
}

# a loop is alive when its pid file names a running "autostart.sh <name>" process. Checking the command line matters:
# pid files stay on /data across a reboot and the number may belong to another process by then (that once left the
# app-request loop not started, so every button and APM's reboot waited forever)
alive() {
  _p=$(cat "$RUN/$1.pid" 2>/dev/null)
  [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null && tr '\0' ' ' < /proc/$_p/cmdline 2>/dev/null | grep -q "autostart.sh $1"
}

# first run after a phone boot: every pid file is from the previous boot
BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
if [ -n "$BOOT" ] && [ "$(cat $RUN/pids.boot 2>/dev/null)" != "$BOOT" ]; then
  rm -f $RUN/*.pid; echo "$BOOT" > $RUN/pids.boot
  rm -f $SHARE/boot_marks
  # the post-fs-data script's mark (written before this first run of the boot)
  [ -f $RUN/early_start ] && cat $RUN/early_start > $SHARE/boot_marks && rm -f $RUN/early_start
fi

mode() { cat $MODE_FILE 2>/dev/null || echo manager; }

# which camera makes the frames (settings -> S20 -> "광각 카메라로 두 영상"): main = the main camera (0) for the road
# frame only (default); uw = the ultra-wide (2) alone for both the wide frame and the road frame (its middle, scaled up)
CAM_FILE=/data/s20pilot/camera.mode
# the cameras: both at once like a comma (main = road frame, ultra-wide = wide frame), always. The old single-camera
# modes stay reachable from SSH for tests (echo main-only|uw-only > /data/s20pilot/camera.mode, autostart.sh
# restart); the old settings switch's "main" / "uw" no longer count
cammode() {
  boot=$(cat /proc/sys/kernel/random/boot_id)
  # both cameras failed this boot (dual_failed holds the boot's id): the ultra-wide alone until the next boot
  [ "$(cat $RUN/dual_failed 2>/dev/null)" = "$boot" ] && { echo uw; return; }
  m=$(cat $CAM_FILE 2>/dev/null)
  case "$m" in uw|uw-only) echo uw; return ;; main|main-only) echo main; return ;; dual) echo dual; return ;; esac
  echo hal  # the default: both cameras straight from the camera HAL
}

# ---- unlock warning (settings -> S20 -> "언락 경고 건너뛰기", experimental, off by default) ----
# Samsung Snapdragon bootloaders boot in the factory test mode (QMMI) while the misc partition starts with "qmmi", and
# then skip the "bootloader unlocked" warning. Only two states are ever written, each only from the other: the first 32 bytes all zero (off) <-> "qmmi" + zeros (on).
# Android then starts with ro.bootmode=qmmi. Undo without Android: recovery -> adb shell ->
#   dd if=/dev/zero of=/dev/block/by-name/misc bs=8 count=1
MISC=/dev/block/by-name/misc
bootwarn_state() {  # on | off | other (e.g. a recovery command waiting there)
  dd if=/dev/zero bs=32 count=1 2>/dev/null > $RUN/zero32
  { printf qmmi; dd if=/dev/zero bs=28 count=1 2>/dev/null; } > $RUN/qmmi32
  dd if=$MISC bs=32 count=1 2>/dev/null > $RUN/misc32
  if cmp -s $RUN/misc32 $RUN/qmmi32; then echo on; elif cmp -s $RUN/misc32 $RUN/zero32; then echo off; else echo other; fi
}
bootwarn_report() {  # for the app: state, and the mode this boot started in
  { echo "$(bootwarn_state) $(getprop ro.bootmode) $(getprop ro.soc.manufacturer)"
    echo "misc[0:32]: $(od -An -tx1 $RUN/misc32 2>/dev/null | tr -s ' \n' ' ')"; } > $SHARE/bootwarn.tmp
  chmod 644 $SHARE/bootwarn.tmp; mv -f $SHARE/bootwarn.tmp $SHARE/bootwarn.txt
}
bootwarn() {  # bootwarn on|off
  case "$(getprop ro.soc.manufacturer)$(getprop ro.hardware)" in *[Qq][Tt][Ii]*|*[Qq]ualcomm*|*qcom*) ;; *)
    say "bootwarn: not a Snapdragon phone, nothing written"; bootwarn_report; return 1 ;; esac
  [ -e $MISC ] || { say "bootwarn: no misc partition"; return 1; }
  mkdir -p /data/s20pilot/backup && chmod 700 /data/s20pilot/backup
  [ -f /data/s20pilot/backup/misc.orig.img ] || dd if=$MISC of=/data/s20pilot/backup/misc.orig.img bs=4096 count=256 2>/dev/null
  cur=$(bootwarn_state)
  if [ "$1" = on ] && [ "$cur" = off ]; then
    printf qmmi | dd of=$MISC bs=4 count=1 conv=notrunc 2>/dev/null; sync
  elif [ "$1" = off ] && [ "$cur" = on ]; then
    dd if=/dev/zero of=$MISC bs=8 count=1 conv=notrunc 2>/dev/null; sync
  elif [ "$cur" != "$1" ]; then
    say "bootwarn: misc holds something else ($cur), nothing written"; bootwarn_report; return 1
  fi
  say "bootwarn: $1 (misc now $(bootwarn_state), applies from the next boot)"
  bootwarn_report
}

# ---- loops (each runs in its own session, started by "start") ----

# The frame rings stay plain files on /data: the try with links into /dev/s20ring (RAM) made the camera never come up
# on the phone (mode change hung on "camera starting"). Links left by that version are removed here
ringdir() {
  for r in road wide imu; do [ -L $SHARE/$r.ring ] && rm -f $SHARE/$r.ring; done
  rm -rf /dev/s20ring 2>/dev/null
}

camloop() {
  quick=0
  while true; do
    rotate $LOG/s20cam.log
    c=$(cammode); args=""
    [ $c = uw ] && args="road=2 wide=2"
    # both cameras at once (like a comma): the camera service patch (s20/android/campatch.sh, until reboot) lets the
    # main and the ultra-wide stream together; like comma's cameras, one road and one wide frame per 50 ms: the bridge
    # copies the road frames on the 20 Hz grid and the wide frame closest in time to each (PairPicker), s20camerad pairs them
    if [ $c = dual ]; then
      if sh $S20/android/campatch.sh ensure >> $LOG/s20cam.log 2>&1; then
        args="road=0 wide=2 pick=pair"
      else  # patch not possible (another Android build?): both frames from the ultra-wide alone, as before
        say "dual cameras: camera service patch failed, ultra-wide alone instead" >> $LOG/s20cam.log
        c=uw; args="road=2 wide=2"
      fi
    fi
    ringdir
    echo $c > $SHARE/cam_active.txt; chmod 644 $SHARE/cam_active.txt
    say "camera bridge start (camera $c)" >> $LOG/s20cam.log
    t0=$(cut -d. -f1 /proc/uptime)
    if [ $c = hal ]; then
      # both cameras straight from the camera HAL (the default; s20cam halauto, as root: no camera service, frames as
      # dma-bufs to s20camerad); the IMU from its own process as before
      sh $S20/android/s20cam.sh imu >> $LOG/s20cam.log 2>&1 &
      # the screen app's camera view while openpilot's s20camerad does not run (manager mode preview)
      sh $S20/chroot/enter_chroot.sh "bash /root/openpilot/s20/camerad/halpreview.sh" >> $LOG/s20cam.log 2>&1 &
      CLASSPATH=$S20/android/s20cam.jar app_process / s20cam.Main halauto >> $LOG/s20cam.log 2>&1
      r=$?; pkill -f "s20cam.Main imu" 2>/dev/null; pkill -f "halpreview" 2>/dev/null
      say "camera bridge exited ($r), restarting in 3 s" >> $LOG/s20cam.log
      sleep 3; continue
    fi
    sh $S20/android/s20cam.sh auto ctrl=off $args >> $LOG/s20cam.log 2>&1
    say "camera bridge exited ($?), restarting in 3 s" >> $LOG/s20cam.log
    # both cameras keep failing (a camera evicted within seconds): the ultra-wide alone for the rest of this boot,
    # instead of the preview going dark / bright with every restart
    if [ $c = dual ] && [ $(( $(cut -d. -f1 /proc/uptime) - t0 )) -lt 15 ]; then quick=$((quick + 1)); else quick=0; fi
    if [ $quick -ge 3 ]; then
      cat /proc/sys/kernel/random/boot_id > $RUN/dual_failed
      say "dual cameras: the bridge failed 3 times in a row, ultra-wide alone until reboot" >> $LOG/s20cam.log
      quick=0
    fi
    sleep 3
  done
}

pilotloop() {
  child=""
  # Android puts us in the "foreground" cpuset (cores 0-6): the prime core 7, where comma pins the driving model,
  # is left out and that pinning is refused. The top-app cpuset has all 8; openpilot started from here inherits it
  for f in /dev/cpuset/top-app/cgroup.procs /dev/cpuset/top-app/tasks; do
    [ -f $f ] && echo $$ > $f 2>/dev/null && { say "openpilot in the top-app cpuset (cores $(cat /dev/cpuset/top-app/cpus 2>/dev/null))" >> $LOG/openpilot.log; break; }
  done
  # stop only our own openpilot: the shared pid file may already be the next loop's (stop() waits for us, but the
  # trap runs late, after the current sleep)
  trap '[ -n "$child" ] && { kill -TERM -$child 2>/dev/null; kill -TERM $child 2>/dev/null; }; exit 0' TERM INT
  while true; do
    rotate $LOG/openpilot.log
    m=$(mode)
    say "openpilot start (mode $m)" >> $LOG/openpilot.log
    # own session/process group, so stopping it also stops everything openpilot started in the chroot
    # in the chroot's tmux session "comma" (APM "tmux log"); s20/tmux_launch.sh waits while it runs
    setsid sh $S20/chroot/enter_chroot.sh "bash /root/openpilot/s20/tmux_launch.sh $m" >> $LOG/openpilot.log 2>&1 &
    child=$!
    echo $child > $RUN/openpilot.pid
    while kill -0 $child 2>/dev/null; do sleep 2; done
    # stopped on purpose (mode change, restart, update): no error screen
    if [ -f $RUN/stopping ]; then say "openpilot stopped (on purpose)" >> $LOG/openpilot.log; exit 0; fi
    say "openpilot exited, restarting in 5 s" >> $LOG/openpilot.log
    # for the app's error screen (comma-like): when it stopped and the end of its log
    { date +%s; tail -n 40 $LOG/openpilot.log; } > $SHARE/op_error.tmp 2>/dev/null
    chmod 644 $SHARE/op_error.tmp; mv -f $SHARE/op_error.tmp $SHARE/op_error.txt
    sleep 5
  done
}

# phone actions asked by the screen app (settings -> device / S20): the app cannot get root without a Magisk prompt,
# so it drops a file with one word into $RUN_CMD and this root loop does it. Only these words are accepted.
cmdloop() {
  mkdir -p $RUN_CMD && chmod 777 $RUN_CMD
  bootwarn_report 2>/dev/null
  while true; do
    for f in $RUN_CMD/*.cmd; do
      [ -f "$f" ] || continue
      a=$(head -c 32 "$f" | tr -cd 'a-z_'); rm -f "$f"
      say "app asked: $a" >> $LOG/autostart.log
      case "$a" in
        # Android's own reboot / power off (saves data itself); without the old "sync" first, which could take ~20 s
        reboot) svc power reboot 2>/dev/null || reboot ;;
        poweroff) svc power shutdown 2>/dev/null || reboot -p ;;
        restart) setsid sh $SELF restart >> $LOG/autostart.log 2>&1 & ;;
        mode_manager) setsid sh $SELF mode manager >> $LOG/autostart.log 2>&1 & ;;
        mode_demo) setsid sh $SELF mode demo >> $LOG/autostart.log 2>&1 & ;;
        update) setsid sh $SELF update >> $LOG/autostart.log 2>&1 & ;;
        # full rebuild: launch_s20.sh cleans (scons -c) and builds everything again at the next start
        rebuild) rm -f /data/s20pilot/rootfs/root/.s20_built; touch /data/s20pilot/rootfs/root/.s20_clean_build
          setsid sh $SELF restart >> $LOG/autostart.log 2>&1 & ;;
        # camera choice; modeld picks its inputs when it starts, so the camera bridge and openpilot restart
        cam_main|cam_uw|cam_dual|cam_hal)
          echo "${a#cam_}" > $CAM_FILE; chmod 644 $CAM_FILE
          setsid sh $SELF restart >> $LOG/autostart.log 2>&1 & ;;
        # the early boot screen in the Magisk boot image (s20/bootspin/install.sh), for `s20bootspin` in SSH
        bootspin_install|bootspin_remove|bootspin_status)
          sh $S20/bootspin/install.sh "${a#bootspin_}" > $SHARE/bootspin.tmp 2>&1; chmod 644 $SHARE/bootspin.tmp
          mv -f $SHARE/bootspin.tmp $SHARE/bootspin.txt ;;
        campatch_on|campatch_off|campatch_status)  # camera service cost limit 300 (s20/android/campatch.sh), `s20campatch`
          sh $S20/android/campatch.sh "${a#campatch_}" > $SHARE/campatch.tmp 2>&1; chmod 644 $SHARE/campatch.tmp
          mv -f $SHARE/campatch.tmp $SHARE/campatch.txt ;;
        halprobe_main|halprobe_wide)  # direct camera HAL bridge test for `s20halprobe` (25 s, camera must be free)
          c=0; [ "$a" = halprobe_wide ] && c=2
          if pgrep -f s20cam.Main > /dev/null; then
            echo "camera in use by the camera bridge: switch to manager mode (offroad) first" > $SHARE/halprobe.txt
          else
            ( CLASSPATH=$S20/android/s20cam.jar app_process / s20cam.Main hal cam=$c w=1920 h=1440 rate=20 secs=25 > $SHARE/halprobe.txt 2>&1
              chmod 644 $SHARE/halprobe.txt
              cp -f $SHARE/halcam${c}_nv12.png $SHARE/halcam${c}_nv21.png /sdcard/Download/ 2>/dev/null ) &  # to look at
            sleep 0.3; chmod 644 $SHARE/halprobe.txt 2>/dev/null
          fi ;;
        rec_toggle)  # the driving screen's record button
          if [ -f $REC_FLAG ]; then rec_stop; else rec_start; fi ;;
        buzz_test) buzz 2 ;;  # `s20buzz`: the reboot vibration, to try it
        buzz_probe)  # `s20buzz probe`: every way to vibrate, one by one 4 s apart, to find the one that moves the motor
          ( o=$SHARE/buzzprobe.txt; t=/sys/class/timed_output
            { echo "vibrate_on=$(settings get system vibrate_on) haptic=$(settings get system haptic_feedback_enabled) ringer=$(settings get global mode_ringer)"
              for d in $t/*; do echo "$d: $(for f in enable intensity force_touch_intensity haptic_engine motor_type multi_freq; do [ -r $d/$f ] && printf '%s=%s ' $f "$(cat $d/$f 2>/dev/null | tr '\n' ' ')"; done)"; done
              echo "vibrators: $(cmd vibrator_manager list 2>&1 | tr '\n' ' ')"
            } > $o 2>&1; chmod 644 $o
            n=1
            for d in $t/vibrator $t/vib; do
              [ -w $d/intensity ] && echo 10000 > $d/intensity 2>/dev/null
              echo "$n: $d/enable 1000 ms -> $(echo 1000 > $d/enable 2>&1 && echo ok)" >> $o; sleep 4; n=$((n + 1))
            done
            echo "$n: cmd vibrator_manager oneshot 1000 ms full amplitude -> $(cmd vibrator_manager synced -f -d s20 oneshot -a 1000 255 2>&1 && echo ok)" >> $o; sleep 4; n=$((n + 1))
            echo "$n: cmd vibrator_manager single 1000 ms -> $(cmd vibrator_manager single -f -d s20 oneshot 1000 2>&1 && echo ok)" >> $o; sleep 4
            echo "done" >> $o ) & ;;
        thermal)  # read only, for `s20thermal`
          thermal_report > $SHARE/thermal.tmp 2>&1; chmod 644 $SHARE/thermal.tmp; mv -f $SHARE/thermal.tmp $SHARE/thermal.txt ;;
        camhal)  # read only, for `s20camhal`: which camera HAL / buffer allocator interfaces this phone has (direct HAL bridge)
          { echo "android $(getprop ro.build.version.release) sdk $(getprop ro.build.version.sdk), vendor sdk $(getprop ro.vendor.build.version.sdk), $(getprop ro.lineage.display.version)"
            echo "persist.vendor.camera.fdcontrol=$(getprop persist.vendor.camera.fdcontrol)"
            echo "--- HIDL (lshal)"; lshal -i 2>/dev/null | grep -i -E "camera|allocator|mapper" | head -n 30
            echo "--- AIDL (service list)"; service list 2>/dev/null | grep -i -E "camera|allocator" | head -n 20
            echo "--- processes"; ps -A -o PID,USER,NAME 2>/dev/null | grep -i -E "camera|allocator" | head -n 20
            echo "--- /dev/dma_heap"; ls /dev/dma_heap 2>/dev/null | tr '\n' ' '; echo
            echo "--- vendor camera libs"; ls /vendor/lib64/hw 2>/dev/null | grep -i -E "camera|gralloc|mapper" | head -n 20
            echo "--- camera ids"; dumpsys media.camera 2>/dev/null | grep -E "Camera ID|Facing|Device version|Resource cost|Conflicting" | head -n 40
          } > $SHARE/camhal.tmp 2>&1; chmod 644 $SHARE/camhal.tmp; mv -f $SHARE/camhal.tmp $SHARE/camhal.txt ;;
        camlib)  # the camera service library to the Download folder, for patching its camera cost limit (read only)
          { # where cameraserver really loads it from (Android 16 moved things around): its memory map, then a search
            cs=$(pidof cameraserver | cut -d' ' -f1)
            f=$(grep -o '/[^ ]*libcameraservice[^ ]*\.so' /proc/$cs/maps 2>/dev/null | head -n 1)
            [ -n "$f" ] || f=$(find /system /system_ext /apex /vendor -name 'libcameraservice*.so' 2>/dev/null | head -n 1)
            # Android 16: the camera service is linked into the cameraserver program itself
            [ -n "$f" ] || f=$(readlink /proc/$cs/exe 2>/dev/null)
            echo "cameraserver pid $cs, its camera service library: ${f:-not found}"
            grep -o '/[^ ]*camera[^ ]*\.so' /proc/$cs/maps 2>/dev/null | sort -u | head -n 20 | sed 's/^/  loaded: /'
            if [ -n "$f" ] && cp -f "$f" $SHARE/libcameraservice.so; then
              chmod 644 $SHARE/libcameraservice.so; cp -f "$f" /sdcard/Download/libcameraservice.so 2>/dev/null
              echo "copied $f ($(stat -c %s "$f") bytes, sha256 $(sha256sum "$f" | cut -d' ' -f1))"
            fi
            echo "android $(getprop ro.build.version.release) sdk $(getprop ro.build.version.sdk), $(getprop ro.lineage.display.version)"
            echo "in the phone's Download folder: libcameraservice.so (send it from the Files app)"; } > $SHARE/camlib.tmp 2>&1
          chmod 644 $SHARE/camlib.tmp; mv -f $SHARE/camlib.tmp $SHARE/camlib.txt ;;
        camdiag)  # can two cameras stream at once (s20/android/camdiag.sh) for `s20camdiag` in SSH; restarts openpilot
          sh $S20/android/camdiag.sh > $SHARE/camdiag.tmp 2>&1; chmod 644 $SHARE/camdiag.tmp; mv -f $SHARE/camdiag.tmp $SHARE/camdiag.txt ;;
        camlist)  # the camera list (s20cam.sh list) for `s20camlist` in SSH: read-only, no camera is opened
          sh $S20/android/s20cam.sh list > $SHARE/camlist.tmp 2>&1; chmod 644 $SHARE/camlist.tmp; mv -f $SHARE/camlist.tmp $SHARE/camlist.txt ;;
        bootlogo_list)  # Samsung boot screen pictures (up_param) for `s20bootlogo` in SSH: backup + list, read only
          sh $S20/android/bootlogo.sh list > $SHARE/bootlogo.tmp 2>&1; chmod 644 $SHARE/bootlogo.tmp; mv -f $SHARE/bootlogo.tmp $SHARE/bootlogo.txt ;;
        boottime)  # boot stage times (ro.boottime.*, ns after the kernel started) for `s20boottime` in SSH, read only
          { echo "uptime $(cut -d' ' -f1 /proc/uptime)"; getprop | grep -E "ro\.boottime\.|boot_completed|bootanim|ro\.bootmode"
            echo "---- android boot progress (events log: name, ms after boot)"
            logcat -d -b events 2>/dev/null | grep -E "boot_progress_|sf_stop_bootanim|wm_boot_animation_done" | sed -E 's/.*(boot_progress_[a-z_]+|sf_stop_bootanim|wm_boot_animation_done)[^0-9]*([0-9]+).*/\1 \2/' | head -n 20
            echo "---- s20 marks (name, s after boot)"; cat $SHARE/boot_marks 2>/dev/null
            echo "---- slow init steps and waits (kernel log, times in s)"
            dmesg 2>/dev/null | grep -E "init: .*(took [0-9]{3,}ms|took [0-9]+\.[0-9]+s|[Ww]ait|processing action \((early-fs|fs|post-fs|post-fs-data|zygote-start|late-fs|boot)\))|starting service '(surfaceflinger|bootanim|zygote|vold|apexd)'|[Mm]agisk|s20spin" | head -n 60
            echo "---- filesystems (what mount_all spent its time on)"
            dmesg 2>/dev/null | grep -iE "fs_mgr|fsck|f2fs|e2fsck|EXT4-fs \(|quota|checkpoint|wait_for_file|Waiting for|timed out" | head -n 40
            echo "---- vold / keys / fsck (logcat, seconds after boot)"
            logcat -d -b main,system,crash -v monotonic 2>/dev/null | grep -iE "vold|keymaster|keymint|fsck|fs_mgr|f2fs|MetadataCrypt|KeyStorage|secure_element|qsee|Waiting for|timed out" | awk '$1+0 < 25' | head -n 60
            echo "---- kernel log lines dropped (ratelimit)"; dmesg 2>/dev/null | grep -c "suppressed"
            echo "---- fstab (late)"; grep -vE "^#|^$" /vendor/etc/fstab.qcom 2>/dev/null | grep -iE "latemount|/data|sdcard|wait" | head -n 15
            echo "---- magisk (log)"; grep -iE "post-fs-data|late_start|module|timeout|blocking" /cache/magisk.log 2>/dev/null | head -n 20
            ls /data/adb/modules 2>/dev/null | tr '\n' ' '; echo; ls /data/adb/post-fs-data.d 2>/dev/null | tr '\n' ' '; echo
          } > $SHARE/boottime.tmp 2>&1; chmod 644 $SHARE/boottime.tmp; mv -f $SHARE/boottime.tmp $SHARE/boottime.txt ;;
        gpscheck)  # Android side of the GPS (permission, location on, satellites) for s20/tests/gps_stat.sh, read only
          { echo "location enabled: $(cmd location is-location-enabled 2>&1)"
            echo "app permission: $(dumpsys package $PKG 2>/dev/null | grep -m1 'ACCESS_FINE_LOCATION' | tr -s ' ')"
            echo "app running: $(pidof $PKG >/dev/null && echo yes || echo no)"
            dumpsys location 2>/dev/null | grep -iE "gps provider|last location|ai\.s20|satellite|TTFF|fix" | head -n 15
          } > $SHARE/gpscheck.tmp 2>&1; chmod 644 $SHARE/gpscheck.tmp; mv -f $SHARE/gpscheck.tmp $SHARE/gpscheck.txt ;;
        bootwarn_on) bootwarn on >> $LOG/autostart.log 2>&1 ;;
        bootwarn_off) bootwarn off >> $LOG/autostart.log 2>&1 ;;
        # Bluetooth remote (s20/glb/bt_remote): Bluetooth on, and Android's Bluetooth settings for pairing
        bt_on) cmd bluetooth_manager enable >/dev/null 2>&1 || svc bluetooth enable 2>/dev/null ;;
        bt_settings) am start -a android.settings.BLUETOOTH_SETTINGS >/dev/null 2>&1 ;;
        wifi_on) cmd wifi set-wifi-enabled enabled ;;
        wifi_off) cmd wifi set-wifi-enabled disabled ;;
        wifi_scan)
          cmd wifi start-scan > /dev/null 2>&1; sleep 4
          cmd wifi list-scan-results > $SHARE/wifi_scan.tmp 2>&1; chmod 644 $SHARE/wifi_scan.tmp; mv -f $SHARE/wifi_scan.tmp $SHARE/wifi_scan.txt ;;
        wifi_connect)
          # 3 lines from the app: SSID, password, security (open/wpa2/wpa3). The password is not logged and the file goes
          f2=$RUN_CMD/wifi_connect.txt
          if [ -f $f2 ]; then
            { read -r ssid; read -r pass; read -r sec; } < $f2; rm -f $f2
            case "$sec" in open|owe|wpa2|wpa3) ;; *) sec=wpa2 ;; esac
            if [ "$sec" = open ]; then r=$(cmd wifi connect-network "$ssid" open 2>&1)
            else r=$(cmd wifi connect-network "$ssid" "$sec" "$pass" 2>&1); fi
            pass=""
            echo "$(date +%T) $ssid: $r" > $SHARE/wifi_result.txt; chmod 644 $SHARE/wifi_result.txt
            say "wifi connect $ssid ($sec): $r" >> $LOG/autostart.log
          fi ;;
        *) say "ignored: $a" >> $LOG/autostart.log ;;
      esac
    done
    sleep 0.3
  done
}

# like comma devices: the camera and full GPU/CPU speed only while driving (started), in demo mode or during the app's
# camera preview; offroad the camera is off and the phone saves power. Stays on 30 s after driving stops.
# Qualcomm's thermal-engine stays stopped: on top of the kernel's own thermal limits it lowers GPU
# clock, backlight and charging by itself, without warning. What is left is the kernel's limits (per-chip throttling)
# and openpilot's (hardwared: no engaging from 96 C, disengaged at 107 C). Its init service name differs between
# builds: every running init service with "thermal-engine" in its name; checked every powerloop round.
thermal_engines() { getprop | sed -n 's/^\[init\.svc\.\([^]]*thermal-engine[^]]*\)\]: \[running\].*/\1/p'; }
thermal_apply() {
  for svc in $(thermal_engines); do
    # init's own stop (ctl.stop): a plain "stop" here is this script's stop() (it stopped openpilot every round)
    setprop ctl.stop $svc && say "thermal: stopped $svc" >> $LOG/autostart.log
  done
}

# Screen recorder (the record button on the driving screen): Android's own screenrecord (the
# hardware video encoder) records the display, in 3-minute files (its longest), to YYYYMMDD-HHMMSS.mp4 in the chroot's
# /root/videos (SFTP / SSH, port 8022) until stopped (the button again, or offroad). The oldest recordings go while
# less than 2 GB is free. Not /sdcard (/data/media/0): that folder is file-based encrypted and its key is not in this
# process's keyring (mkdir there failed: "Required key not available"); /data/s20pilot, like the rootfs, is fine.
REC_DIR=$ROOTFS/root/videos
REC_FLAG=$RUN/recording
rec_start() {
  [ -f $REC_FLAG ] && return
  touch $REC_FLAG
  setsid sh $SELF recloop > /dev/null 2>&1 < /dev/null &
}
rec_stop() {
  [ -f $REC_FLAG ] || return
  rm -f $REC_FLAG
  pkill -INT -x screenrecord 2>/dev/null  # SIGINT: screenrecord finishes the file properly
}
recloop() {
  mkdir -p $REC_DIR
  say "screen recording on ($REC_DIR)" >> $LOG/autostart.log
  while [ -f $REC_FLAG ]; do
    while [ "$(df -k /data | awk 'NR==2 {print $4}')" -lt 2097152 ]; do
      o=$(ls -tr $REC_DIR/*.mp4 2>/dev/null | head -n 1); [ -n "$o" ] || break
      rm -f "$o" && say "screen recording: deleted $o (less than 2 GB free)" >> $LOG/autostart.log
    done
    f=$REC_DIR/$(date +%Y%m%d-%H%M%S).mp4
    { date +%s; basename $f; } > $SHARE/rec.txt; chmod 644 $SHARE/rec.txt
    screenrecord --bit-rate 4000000 --time-limit 180 $f >> $LOG/autostart.log 2>&1
    [ -f $f ] || say "screen recording: $f not written (log above)" >> $LOG/autostart.log
    chmod 644 $f 2>/dev/null
  done
  rm -f $SHARE/rec.txt
  say "screen recording off" >> $LOG/autostart.log
}

# battery charged up to 85 % (fixed): in the car the phone is always on power, and kept full and hot the battery wears
# and can swell. The Samsung battery driver's batt_full_capacity (One UI's "protect battery"); written when it differs
# (every powerloop round).
BATT_FULL=/sys/class/power_supply/battery/batt_full_capacity
CHARGE_LIMIT=85
charge_apply() {
  [ -f $BATT_FULL ] || return
  cur=$(cat $BATT_FULL 2>/dev/null)
  case "$cur" in "$CHARGE_LIMIT"|"$CHARGE_LIMIT "*) return ;; esac
  echo $CHARGE_LIMIT > $BATT_FULL 2>/dev/null && say "battery: charge limit $CHARGE_LIMIT % (was $cur)" >> $LOG/autostart.log
}

# read only, for `s20thermal`: who limits the phone's temperature and at which temperatures
thermal_report() {
  echo "--- thermal services"; getprop | grep -i 'init\.svc\..*therm'
  echo "--- thermal processes"; ps -A -o PID,USER,NAME 2>/dev/null | grep -i therm
  echo "--- zones (type temp policy: trips type@C)"
  for z in /sys/class/thermal/thermal_zone*; do
    t=$(cat $z/type 2>/dev/null)
    case "$t" in *cpu*|*gpu*|*skin*|*batt*|*xo*|*quiet*|*ap*|*soc*) ;; *) continue ;; esac
    trips=""
    for tp in $z/trip_point_*_temp; do
      [ -f $tp ] || continue
      n=${tp%_temp}; trips="$trips $(cat ${n}_type 2>/dev/null)@$(( $(cat $tp) / 1000 ))"
    done
    echo "$t $(( $(cat $z/temp 2>/dev/null) / 1000 ))C $(cat $z/policy 2>/dev/null) $(cat $z/mode 2>/dev/null):$trips"
  done
  echo "--- cooling devices now (cur/max)"
  for c in /sys/class/thermal/cooling_device*; do
    t=$(cat $c/type 2>/dev/null); case "$t" in *cpu*|*gpu*|*backlight*|*batt*|*thermal-cluster*) ;; *) continue ;; esac
    echo "$t $(cat $c/cur_state)/$(cat $c/max_state)"
  done
  B=/sys/class/power_supply/battery
  echo "--- battery: $(cat $B/capacity 2>/dev/null) %, $(cat $B/status 2>/dev/null), $(( $(cat $B/temp 2>/dev/null || echo 0) / 10 )) C, charge limit (batt_full_capacity): $(cat $B/batt_full_capacity 2>/dev/null || echo 'not on this kernel')"
  K=/sys/class/kgsl/kgsl-3d0
  echo "--- GPU: thermal_pwrlevel $(cat $K/thermal_pwrlevel 2>/dev/null), max_gpuclk $(cat $K/max_gpuclk 2>/dev/null), cur $(cat $K/devfreq/cur_freq 2>/dev/null)"
  echo "--- CPU limits (scaling_max / cpuinfo_max, kHz)"
  for p in /sys/devices/system/cpu/cpufreq/policy*; do echo "$(basename $p): $(cat $p/scaling_max_freq) / $(cat $p/cpuinfo_max_freq)"; done
}

powerloop() {
  fast=1; off_since=$(date +%s); last_unboost=""
  while true; do
    now=$(date +%s)
    drive=0
    [ "$(mode)" = demo ] && drive=1
    grep -q '"started":true' $SHARE/ui.json 2>/dev/null && drive=1
    if [ $drive = 1 ]; then off_since=0; elif [ $off_since = 0 ]; then off_since=$now; fi
    on=$drive
    [ $drive = 0 ] && [ $fast = 1 ] && [ $((now - off_since)) -lt 30 ] && on=1
    # the camera starts only for driving (demo, preview); the 30 s after driving only keeps a running camera on
    cam=$drive
    [ $on = 1 ] && alive camloop && cam=1
    [ -f $SHARE/preview ] && [ $((now - $(stat -c %Y $SHARE/preview))) -lt 15 ] && cam=1  # the app touches it while previewing
    if [ $cam = 1 ] && ! alive camloop; then
      setsid sh $SELF camloop > /dev/null 2>&1 & echo $! > $RUN/camloop.pid
      say "camera on" >> $LOG/autostart.log
    elif [ $cam = 0 ] && alive camloop; then
      kill -TERM "$(cat $RUN/camloop.pid)" 2>/dev/null; rm -f $RUN/camloop.pid; pkill -f s20cam.Main 2>/dev/null; pkill -f halpreview 2>/dev/null
      say "camera off (offroad)" >> $LOG/autostart.log
    fi
    if [ $on = 1 ] && [ $fast = 0 ]; then
      sh $S20/android/perf.sh > /dev/null 2>&1; fast=1; say "GPU/CPU full speed (driving)" >> $LOG/autostart.log
    elif [ $on = 0 ] && [ $fast = 1 ]; then
      sh $S20/android/perf.sh normal > /dev/null 2>&1; fast=0; say "GPU/CPU power saving (offroad)" >> $LOG/autostart.log
    fi
    thermal_apply
    charge_apply
    [ $drive = 0 ] && rec_stop  # recording ends when openpilot goes offroad
    # the camera HAL's perf locks come back whenever a camera (re)opens: undo them while driving (perf.sh unboost)
    if [ $fast = 1 ]; then
      u=$(sh $S20/android/perf.sh unboost 2>/dev/null)
      [ -n "$u" ] && [ "$u" != "$last_unboost" ] && say "camera boost undone: $(echo $u)" >> $LOG/autostart.log
      last_unboost=$u
    fi
    sleep 2
  done
}

# Wi-Fi state for the screen app (home sidebar, settings -> network), like comma devices show it
netloop() {
  while true; do
    st=$(cmd wifi status 2>/dev/null)
    en=false; echo "$st" | grep -q "Wifi is enabled" && en=true
    ssid=$(echo "$st" | sed -n 's/.*Wifi is connected to "\(.*\)".*/\1/p' | head -1 | sed 's/[\\"]//g')
    rssi=$(echo "$st" | grep 'WifiInfo:' | grep -o 'RSSI: -[0-9]*' | head -1 | grep -o -- '-[0-9]*$')
    [ -n "$rssi" ] || rssi=$(dumpsys wifi 2>/dev/null | grep -o 'rssi=-[0-9]*' | head -1 | grep -o -- '-[0-9]*$')
    freq=$(echo "$st" | grep 'WifiInfo:' | grep -o 'Frequency: [0-9]*' | head -1 | grep -o '[0-9]*$')
    ip=$(ip -4 -o addr show wlan0 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1)
    hs=$(ip -4 -o addr 2>/dev/null | grep -E ' (swlan0|ap0|wlan1) ' | awk '{print $4}' | cut -d/ -f1 | head -1)
    ssh=false; [ "$(param SshEnabled)" = 1 ] && ssh=true
    ssh_up=false; pgrep -f "sshd -D -e -f /root/openpilot/s20/ssh" > /dev/null && ssh_up=true
    printf '{"t":%s,"wifi":%s,"ssid":"%s","rssi":%s,"freq":%s,"ip":"%s","hotspot_ip":"%s","ssh":%s,"ssh_up":%s}\n' \
      "$(date +%s)" "$en" "$ssid" "${rssi:-0}" "${freq:-0}" "$ip" "$hs" "$ssh" "$ssh_up" > $SHARE/net.tmp && chmod 644 $SHARE/net.tmp && mv -f $SHARE/net.tmp $SHARE/net.json
    sleep 5
  done
}

# SSH like an EON (port 8022, keys only): runs in the chroot while openpilot's SshEnabled param is on (settings -> developer)
sshloop() {
  child=""
  while true; do
    want=0; [ "$(param SshEnabled)" = 1 ] && want=1
    if [ $want = 1 ] && ! { [ -n "$child" ] && kill -0 $child 2>/dev/null; }; then
      rotate $LOG/ssh.log
      setsid sh $S20/chroot/enter_chroot.sh "bash /root/openpilot/s20/ssh/setup_ssh.sh && exec /usr/sbin/sshd -D -e -f /root/openpilot/s20/ssh/sshd_config" >> $LOG/ssh.log 2>&1 &
      child=$!; say "ssh on (port 8022)" >> $LOG/autostart.log
    elif [ $want = 0 ] && [ -n "$child" ] && kill -0 $child 2>/dev/null; then
      kill -TERM -$child 2>/dev/null; child=""; say "ssh off" >> $LOG/autostart.log
    fi
    sleep 5
  done
}

# two vibrations the moment the phone starts to reboot or power off (the power menu, APM, the settings button): Android
# sets sys.shutdown.requested first thing (ShutdownThread), seconds before processes are killed; sys.powerctl covers a
# plain "reboot". TERM is ignored so init's shutdown does not cut the buzz short.
byeloop() {
  trap '' TERM
  while true; do
    if [ -n "$(getprop sys.shutdown.requested)$(getprop sys.powerctl)" ]; then
      say "phone shutting down ($(getprop sys.shutdown.requested)$(getprop sys.powerctl))" >> $LOG/autostart.log
      buzz 2; exit 0
    fi
    sleep 0.5
  done
}

# vibrate n times (Android 12+: vibrator_manager; older: vibrator). -f: also in silent / do not disturb mode
buzz() {  # n vibrations; which command worked (or that none did) goes to the log
  i=0; how=""
  while [ $i -lt ${1:-1} ]; do
    # the kernel's vibrator first (the Samsung driver the vibrator HAL uses): Android's "cmd vibrator..." can end
    # without an error yet not vibrate (vibration turned off in the settings, or a usage the settings mute)
    # Samsung's timed_output driver vibrates at its "intensity" (0..10000), which stays 0 until the vibrator HAL sets
    # it: set it to full first, else enable is accepted and nothing moves
    # `s20buzz probe`: timed_output/vibrator at full intensity moves this phone's motor (1 s, felt); "vib" has no
    # enable file and Android's cmd vibrator_manager reports ok without vibrating
    t=/sys/class/timed_output/vibrator
    [ -w $t/intensity ] && echo 10000 > $t/intensity 2>/dev/null
    if [ -w $t/enable ] && echo 700 > $t/enable 2>/dev/null; then
      how="$t (intensity $(cat $t/intensity 2>/dev/null))"
    elif [ -w /sys/class/leds/vibrator/activate ] && echo 400 > /sys/class/leds/vibrator/duration 2>/dev/null \
        && echo 1 > /sys/class/leds/vibrator/activate 2>/dev/null; then
      how="leds/vibrator"
    elif cmd vibrator_manager synced -f -d s20 oneshot 400 > /dev/null 2>&1; then how="vibrator_manager"
    elif cmd vibrator vibrate -f 400 > /dev/null 2>&1; then how="vibrator -f"
    else how="none worked"
    fi
    sleep 1.4; i=$((i + 1))
  done
  say "buzz x${1:-1}: $how (vibrators: $(ls -d /sys/class/timed_output/* /sys/class/leds/*vib* 2>/dev/null | tr '\n' ' ')) (vibrator files: $(ls /sys/class/timed_output/vibrator 2>/dev/null | tr '\n' ' '))" >> $LOG/autostart.log
}

stop_helpers() {  # the app-request, network and SSH loops (they keep running across "stop"; restart renews them)
  for l in cmdloop netloop sshloop byeloop; do alive $l && kill "$(cat $RUN/$l.pid)" 2>/dev/null; rm -f $RUN/$l.pid; done
  pkill -f "sshd -D -e -f /root/openpilot/s20/ssh" 2>/dev/null
}

stop_child() {
  if [ -f $RUN/openpilot.pid ]; then
    p=$(cat $RUN/openpilot.pid)
    kill -TERM -$p 2>/dev/null; kill -TERM $p 2>/dev/null
    for i in 1 2 3 4 5 6 7 8 9 10; do kill -0 $p 2>/dev/null || break; sleep 1; done
    kill -KILL -$p 2>/dev/null
    rm -f $RUN/openpilot.pid
  fi
  # openpilot runs in the chroot's tmux session (its own process group): stop that too
  sh $S20/chroot/enter_chroot.sh "bash /root/openpilot/s20/tmux_launch.sh stop" > /dev/null 2>&1
}

# ---- commands ----

# The Samsung camera HAL runs face detection on every frame (its FD engine and FD hardware) unless told not to;
# openpilot needs no faces. The HAL reads persist.vendor.camera.fdcontrol when it starts (0 = off), so the first time
# this is set it applies from the next reboot.
camhal_tune() {
  [ "$(getprop persist.vendor.camera.fdcontrol)" = 0 ] && return
  if command -v resetprop > /dev/null; then resetprop -p persist.vendor.camera.fdcontrol 0; else setprop persist.vendor.camera.fdcontrol 0; fi
  say "camera HAL face detection off (persist.vendor.camera.fdcontrol=$(getprop persist.vendor.camera.fdcontrol), from the next reboot)" >> $LOG/s20cam.log
}

start() {
  rm -f $RUN/stopping
  camhal_tune
  [ -f $SVC ] && write_svc
  if ! alive cmdloop; then setsid sh $SELF cmdloop > /dev/null 2>&1 & echo $! > $RUN/cmdloop.pid; fi  # app requests
  if ! alive netloop; then setsid sh $SELF netloop > /dev/null 2>&1 & echo $! > $RUN/netloop.pid; fi  # Wi-Fi state
  if ! alive sshloop; then setsid sh $SELF sshloop > /dev/null 2>&1 & echo $! > $RUN/sshloop.pid; fi  # SSH (APM)
  if ! alive byeloop; then setsid sh $SELF byeloop > /dev/null 2>&1 & echo $! > $RUN/byeloop.pid; fi  # buzz on reboot
  if alive pilotloop || pgrep -f "autostart.sh pilotloop" > /dev/null; then say "already running (autostart.sh restart to restart)"; return; fi
  say "start, mode $(mode)"
  echo "autostart_start $(cut -d' ' -f1 /proc/uptime)" >> $SHARE/boot_marks; chmod 666 $SHARE/boot_marks 2>/dev/null
  bootanim_sync
  sh $S20/android/perf.sh > /dev/null 2>&1  # full speed while openpilot starts; powerloop saves power once offroad
  setenforce 0 2>/dev/null
  setsid sh $SELF powerloop > /dev/null 2>&1 &
  echo $! > $RUN/powerloop.pid
  setsid sh $SELF pilotloop > /dev/null 2>&1 &
  echo $! > $RUN/pilotloop.pid
  start_screen
}

# the screen app needs Android up (package manager, activity manager); openpilot is already starting meanwhile
start_screen() {
  i=0; until [ "$(getprop sys.boot_completed)" = "1" ] || [ $i -ge 240 ]; do sleep 0.5; i=$((i + 1)); done
  settings put global stay_on_while_plugged_in 7 2>/dev/null  # screen stays on while charging (car USB)
  # an updated screen app (after a git pull, e.g. APM's "git pull" + reboot) is installed here, not only by "install"
  sum=$(md5sum $S20/ui/app/s20ui.apk 2>/dev/null | cut -d' ' -f1)
  if [ -n "$sum" ] && [ "$sum" != "$(cat $RUN/apk.md5 2>/dev/null)" ]; then
    cp -f $S20/ui/app/s20ui.apk /data/local/tmp/s20ui.apk && chmod 644 /data/local/tmp/s20ui.apk
    pm install -r /data/local/tmp/s20ui.apk > /dev/null 2>&1 && echo "$sum" > $RUN/apk.md5 && say "screen app updated"
  fi
  # GNSS for openpilot (the app's GpsBridge -> gps.json -> s20gpsd): location on, permission for the app
  cmd location set-location-enabled true 2>/dev/null
  pm grant $PKG android.permission.ACCESS_FINE_LOCATION 2>/dev/null; pm grant $PKG android.permission.ACCESS_COARSE_LOCATION 2>/dev/null
  input keyevent KEYCODE_WAKEUP 2>/dev/null
  am start -n $PKG/.MainActivity > /dev/null 2>&1
  say "started: openpilot, screen app (camera and full speed while driving)"
  bootwarn_report 2>/dev/null
  echo "screen_app $(cut -d' ' -f1 /proc/uptime)" >> $SHARE/boot_marks
}

stop() {
  touch $RUN/stopping  # pilotloop: the openpilot exit that follows is not an error
  # for the screen app (shown when openpilot stays down): when and from where it was stopped
  { date +%s; echo "autostart.sh $ARGS -> stop ($(date +%T))"; } > $SHARE/stop_reason.txt 2>/dev/null
  chmod 644 $SHARE/stop_reason.txt 2>/dev/null
  say "stop asked by: autostart.sh $ARGS" >> $LOG/openpilot.log
  for l in pilotloop powerloop camloop; do
    if alive $l; then
      _lp=$(cat $RUN/$l.pid); kill -TERM "$_lp" 2>/dev/null
      # wait until it is really gone (a shell runs its trap only after its current sleep): a loop still alive when
      # the next start() runs would stop the new openpilot
      for _ in 1 2 3 4 5 6; do kill -0 "$_lp" 2>/dev/null || break; sleep 1; done
      kill -KILL "$_lp" 2>/dev/null
    fi
    rm -f $RUN/$l.pid
  done
  # any copy the pid files do not know about (two pilotloops took turns stopping each other's openpilot every 7 s:
  # each new tmux session stops the other one)
  for l in pilotloop powerloop camloop; do pkill -TERM -f "autostart.sh $l" 2>/dev/null; done
  sleep 1
  for l in pilotloop powerloop camloop; do pkill -KILL -f "autostart.sh $l" 2>/dev/null; done
  stop_child
  pkill -f s20cam.Main 2>/dev/null; pkill -f halpreview 2>/dev/null
  say "stopped"
}

status() {
  for l in powerloop camloop pilotloop cmdloop netloop sshloop byeloop; do alive $l && say "$l running" || say "$l NOT running"; done
  pgrep -f s20cam.Main > /dev/null && say "camera bridge (s20cam) running" || say "camera bridge NOT running"
  say "mode: $(mode), camera: $(cammode)"
  say "unlock warning skip: $(bootwarn_state), this boot: ro.bootmode=$(getprop ro.bootmode)"
  if [ -f /data/s20pilot/share/ui.json ]; then
    age=$(( $(date +%s) - $(stat -c %Y /data/s20pilot/share/ui.json) ))
    say "screen data (ui.json) written ${age}s ago"
  fi
  echo "---- openpilot.log"; tail -n 15 $LOG/openpilot.log 2>/dev/null
  echo "---- s20cam.log"; tail -n 5 $LOG/s20cam.log 2>/dev/null
}

# the boot script Magisk runs: openpilot starts as soon as /data is there (it does not need Android's boot to finish,
# that was ~15 s of waiting); start() then waits for Android only for the screen app. Rewritten by start() so a
# phone set up with the older script gets this one from its next boot.
write_svc() {
  mkdir -p /data/adb/service.d
  cat > $SVC.tmp <<EOF
#!/system/bin/sh
# s20pilot: openpilot at boot (installed by s20/android/autostart.sh install; remove with autostart.sh uninstall)
until [ -f $SELF ]; do sleep 0.5; done
mkdir -p $LOG
sh $SELF start >> $LOG/autostart.log 2>&1
EOF
  if cmp -s $SVC.tmp $SVC; then rm -f $SVC.tmp; else mv -f $SVC.tmp $SVC; chmod 755 $SVC; fi
  # openpilot from post-fs-data (Magisk, right after /data is mounted, ~12 s after the kernel) instead of late_start
  # (service.d, after the boot animation): started in the background, Magisk's post-fs-data stage must not wait for
  # it. start() waits for Android itself only for the screen app; service.d's start then finds it running.
  mkdir -p /data/adb/post-fs-data.d
  cat > $PFD.tmp <<EOF
#!/system/bin/sh
# s20pilot: openpilot as early as /data is up (installed by s20/android/autostart.sh; remove with autostart.sh uninstall)
[ -f $SELF ] || exit 0
mkdir -p $LOG $SHARE $RUN
echo "early_start \$(cut -d' ' -f1 /proc/uptime)" > $RUN/early_start
setsid sh $SELF start >> $LOG/autostart.log 2>&1 < /dev/null &
EOF
  if cmp -s $PFD.tmp $PFD; then rm -f $PFD.tmp; else mv -f $PFD.tmp $PFD; chmod 755 $PFD; fi
}

# after an update: the boot animation in the Magisk module follows the repo's (from the next boot); another module
# replacing the boot animation too would hide ours
bootanim_sync() {
  # the GC pilot boot animation (s20/ui/bootanim, after the Samsung logo until the screen app) in our Magisk module,
  # from the next boot: the module is made when missing and kept equal to the repo's after an update
  ANIM=$S20/ui/bootanim/bootanimation.zip
  [ -f $ANIM ] || return 0
  if [ ! -f $MOD/module.prop ]; then
    rm -rf $MOD; mkdir -p $MOD/system/product/media
    cp -f $ANIM $MOD/system/product/media/bootanimation.zip && chmod 644 $MOD/system/product/media/bootanimation.zip
  fi
  printf 'id=s20bootanim\nname=s20 openpilot boot logo\nversion=2\nversionCode=2\nauthor=s20pilot\ndescription=GC pilot boot animation for openpilot on the S20 FE\n' > $MOD/module.prop
  rm -f $MOD/disable
  for t in $(find $MOD/system -name bootanimation.zip 2>/dev/null); do
    cmp -s $ANIM $t || { cp -f $ANIM $t && chmod 644 $t && say "boot logo updated: $t (from the next boot)"; }
  done
  # another module that only swaps the boot animation (lineage_short_boot: the Lineage screen at the end of the boot)
  # would hide ours: turned off once (its 'disable' file, as Magisk's switch; it can be turned on again there);
  # one that does more is only reported
  for m in /data/adb/modules/*; do
    [ "$m" = "$MOD" ] || [ -f $m/disable ] || [ -f $m/remove ] && continue
    find $m/system -name 'bootanimation*.zip' 2>/dev/null | grep -q . || continue
    others=$(find $m -type f ! -name 'bootanimation*.zip' ! -name module.prop ! -name '*.md' ! -name 'update*' 2>/dev/null | grep -v META-INF | head -n 1)
    if [ -z "$others" ] && [ ! -f /data/s20pilot/.gc_bootanim_$(basename $m) ]; then
      touch $m/disable /data/s20pilot/.gc_bootanim_$(basename $m)
      say "Magisk module $(basename $m) off (it replaced the boot animation; ours from the next boot)"
    else
      say "WARN: Magisk module $(basename $m) also replaces the boot animation: turn it off in Magisk to see ours"
    fi
  done
  return 0
}

install() {
  # 1. start at boot (Magisk runs /data/adb/service.d/*.sh as root once /data is up)
  write_svc
  say "autostart at boot: $SVC"

  # 2. boot logo: a Magisk module replaces the boot animation (from the next boot)
  ANIM=$S20/ui/bootanim/bootanimation.zip
  if [ -f $ANIM ]; then
    rm -rf $MOD; mkdir -p $MOD
    printf 'id=s20bootanim\nname=s20 openpilot boot logo\nversion=1\nversionCode=1\nauthor=s20pilot\ndescription=comma boot animation for openpilot on the S20 FE\n' > $MOD/module.prop
    n=0
    for d in /product/media /system/product/media /system/media; do
      if [ -f $d/bootanimation.zip ]; then
        case $d in /product/*) t=$MOD/system/product/media ;; *) t=$MOD$d ;; esac
        mkdir -p $t && cp -f $ANIM $t/bootanimation.zip && chmod 644 $t/bootanimation.zip && n=$((n+1))
      fi
    done
    [ $n = 0 ] && { mkdir -p $MOD/system/product/media; cp -f $ANIM $MOD/system/product/media/; chmod 644 $MOD/system/product/media/bootanimation.zip; }
    say "boot logo: Magisk module $MOD (from the next boot)"
  else
    say "WARN: $ANIM missing, boot logo not changed"
  fi

  # 3. the screen app, as the home screen
  cp -f $S20/ui/app/s20ui.apk /data/local/tmp/s20ui.apk && chmod 644 /data/local/tmp/s20ui.apk
  pm install -r /data/local/tmp/s20ui.apk > /dev/null && say "app installed" && md5sum $S20/ui/app/s20ui.apk | cut -d' ' -f1 > $RUN/apk.md5
  cmd role add-role-holder --user 0 android.app.role.HOME $PKG 0 2>/dev/null \
    || cmd package set-home-activity --user 0 $PKG/.MainActivity 2>/dev/null
  say "home screen: $(cmd role get-role-holders --user 0 android.app.role.HOME 2>/dev/null)"
  # no swipe lock screen (only works without a PIN/pattern): straight to the home screen like a comma 3
  locksettings set-disabled true > /dev/null 2>&1 && say "swipe lock screen off"

  [ -f $MODE_FILE ] || echo manager > $MODE_FILE
  say "installed. Reboot the phone to see it: adb reboot"
}

# update: check for new commits first; if there are none, say so and change nothing. Otherwise git pull, install
# (app, boot logo, autostart) and restart. The result goes to share/update_result.txt for the app.
update_result() {
  echo "$(date +%s) $*" > $SHARE/update_result.tmp && chmod 644 $SHARE/update_result.tmp && mv -f $SHARE/update_result.tmp $SHARE/update_result.txt
  say "update: $*"
}

update() {
  # one at a time (a second press while one runs is ignored); a stuck network gets 90 s, then the result says so
  if alive update; then say "update: already running"; return 0; fi
  echo $$ > $RUN/update.pid
  say "update: checking"
  update_result "확인 중..."
  out=$(sh $S20/chroot/enter_chroot.sh "cd /root/openpilot && timeout 90 git -c http.lowSpeedLimit=1000 -c http.lowSpeedTime=30 fetch -q origin && echo CUR \$(git rev-parse --short HEAD) && echo NEW \$(git rev-parse --short @{u})" 2>&1)
  cur=$(echo "$out" | sed -n 's/^CUR //p'); new=$(echo "$out" | sed -n 's/^NEW //p')
  if [ -z "$cur" ] || [ -z "$new" ]; then
    update_result "확인 실패 (인터넷 연결 확인): $(echo "$out" | grep -v WARN | tail -1)"; return 1
  fi
  if [ "$cur" = "$new" ]; then
    update_result "업데이트 없음 — 최신 버전입니다 ($cur)"; return 0
  fi
  # comma's big-GPU models (big_*_tinygrad.pkl, hundreds of MB in git lfs) are not used here: never downloaded (they
  # made the pull run past its time limit and stop half way, 2026-11-30)
  if ! sh $S20/chroot/enter_chroot.sh "cd /root/openpilot && git config lfs.fetchexclude 'openpilot/selfdrive/modeld/models/big_*' && timeout 600 git pull -q --ff-only" >> $LOG/autostart.log 2>&1; then
    # an earlier pull that stopped half way (e.g. a file it could not fetch) leaves some files changed, and every later
    # pull then refuses ("local changes would be overwritten"). Nothing on the phone edits this checkout (the S20
    # patches live in the submodules, untouched by this): put the files back as they were committed and try once more
    # the checkout back to $cur, and files the new commits add that a half-done pull left untracked (they block the
    # next pull: "untracked working tree files would be overwritten by merge") removed
    say "update: pull failed, putting the checkout back to $cur and trying again" >> $LOG/autostart.log
    if ! sh $S20/chroot/enter_chroot.sh "cd /root/openpilot && git reset -q --hard HEAD && git diff --name-only --diff-filter=A HEAD @{u} | while read f; do [ -e \"\$f\" ] && ! git ls-files --error-unmatch \"\$f\" > /dev/null 2>&1 && rm -f \"\$f\"; done; timeout 600 git pull -q --ff-only" >> $LOG/autostart.log 2>&1; then
      update_result "업데이트 실패 (git pull): $cur 그대로 — 기록: log/autostart.log"; return 1
    fi
  fi
  # submodules (opendbc, panda, ...) follow the pulled commit; the S20 patches are put back by launch_s20.sh
  if ! sh $S20/chroot/enter_chroot.sh "cd /root/openpilot && bash s20/submodules.sh" >> $LOG/autostart.log 2>&1; then
    update_result "업데이트 $cur → $new, 하위 저장소 받기 실패 (인터넷 확인 후 다시 업데이트)"; return 1
  fi
  update_result "업데이트 $cur → $new, 적용하고 다시 시작합니다"
  install
  stop; stop_helpers; sleep 2; start
  say "update: done"
}

uninstall() {
  stop
  stop_helpers
  rm -f $SVC $PFD
  [ -d $MOD ] && touch $MOD/remove  # Magisk removes the module at the next boot
  cmd role remove-role-holder --user 0 android.app.role.HOME $PKG 0 2>/dev/null
  locksettings set-disabled false > /dev/null 2>&1
  say "uninstalled (the app stays; the boot logo is restored at the next boot; pick the home app when asked)"
}

case "$1" in
  install) install ;;
  uninstall) uninstall ;;
  start) start ;;
  stop) stop ;;
  restart) stop; stop_helpers; sleep 2; start ;;
  update) update ;;
  status) status ;;
  mode)
    case "$2" in manager|demo) echo $2 > $MODE_FILE; say "mode $2"; stop; sleep 2; start ;;
      *) echo "mode manager|demo (now: $(mode))" ;; esac ;;
  camloop) camloop ;;
  powerloop) powerloop ;;
  recloop) recloop ;;
  cmdloop) cmdloop ;;
  netloop) netloop ;;
  buzz) buzz ${2:-1} ;;
  sshloop) sshloop ;;
  byeloop) byeloop ;;
  pilotloop) pilotloop ;;
  *) sed -n '2,13p' $0 ;;
esac
