#!/system/bin/sh
# GPU (Adreno 650) and CPU speed. Like comma devices: full speed only while driving (autostart.sh powerloop),
# the phone's own power saving offroad. Run as root:
#   sh perf.sh          full speed: GPU at max clock (resting between model runs); the prime core (7, the driving model's, comma's pinning) at
#                       max; the other CPUs on the phone's own governor (all CPUs at max made the CPU much hotter
#                       for nothing: the model runs on the GPU and core 7). S20_CPU_MAX=1 puts every CPU at max again
#   sh perf.sh normal   back to the phone's settings (saved before the first full-speed switch)
#   sh perf.sh show     print the state
#   sh perf.sh unboost  undo the camera's own boosts (autostart's powerloop, every 2 s while driving): with both cameras
#                       open, the camera HAL's perf locks set sched_boost and pin the little and big clusters' lowest clock
#                       near their top (cpu_stat.sh: big cores at 2419 MHz with 26 % load), heat for nothing.
#                       S20_CAM_BOOST=1 leaves them
K=/sys/class/kgsl/kgsl-3d0
ORIG=/data/s20pilot/run/perf_orig.txt
GPU_FILES="$K/devfreq/governor $K/devfreq/min_freq $K/default_pwrlevel $K/min_pwrlevel $K/thermal_pwrlevel $K/force_clk_on $K/force_bus_on $K/force_rail_on $K/idle_timer"

show() {
  echo "GPU governor: $(cat $K/devfreq/governor 2>/dev/null)  cur: $(cat $K/devfreq/cur_freq 2>/dev/null)  max: $(cat $K/devfreq/max_freq 2>/dev/null)"
  echo "GPU busy: $(cat $K/gpu_busy_percentage 2>/dev/null)  pwrlevel: $(cat $K/default_pwrlevel 2>/dev/null) (0 = fastest)"
  for p in /sys/devices/system/cpu/cpufreq/policy*; do
    echo "CPU $(basename $p): $(cat $p/scaling_governor)  cur $(cat $p/scaling_cur_freq)  max $(cat $p/cpuinfo_max_freq)"
  done
  echo "sched_boost: $(cat /proc/sys/kernel/sched_boost 2>/dev/null)  msm_performance min: $(cat $MSM 2>/dev/null)"
  echo "temps: $(cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null | head -8 | tr '\n' ' ')"
  for c in /sys/devices/system/cpu/cpu*/core_ctl; do
    [ -f $c/min_cpus ] && echo "core_ctl $(basename $(dirname $c)): min $(cat $c/min_cpus) max $(cat $c/max_cpus) active $(cat $c/active_cpus 2>/dev/null)"
  done
}

save() {  # the phone's own settings, once per boot while they are still untouched
  [ "$(cat $K/devfreq/governor 2>/dev/null)" = "performance" ] && return
  mkdir -p /data/s20pilot/run
  : > $ORIG.tmp
  for f in $GPU_FILES; do [ -f $f ] && echo "$f $(cat $f)" >> $ORIG.tmp; done
  for p in /sys/devices/system/cpu/cpufreq/policy*; do
    echo "$p/scaling_governor $(cat $p/scaling_governor)" >> $ORIG.tmp
    echo "$p/scaling_min_freq $(cat $p/scaling_min_freq)" >> $ORIG.tmp
  done
  for c in /sys/devices/system/cpu/cpu*/core_ctl/min_cpus; do [ -f $c ] && echo "$c $(cat $c)" >> $ORIG.tmp; done
  mv -f $ORIG.tmp $ORIG
}

MSM=/sys/module/msm_performance/parameters/cpu_min_freq

unboost() {  # prints what it changed (nothing when already undone)
  [ "$S20_CAM_BOOST" = 1 ] && return
  b=$(cat /proc/sys/kernel/sched_boost 2>/dev/null)
  [ -n "$b" ] && [ "$b" != 0 ] && echo 0 > /proc/sys/kernel/sched_boost 2>/dev/null && echo "sched_boost $b -> 0"
  if [ -f $MSM ]; then  # "cpu:kHz ..." the perf HAL's lowest clock per CPU (0 = none); the prime core 7 is ours
    m=$(cat $MSM 2>/dev/null | tr ' ' '\n' | grep -v '^7:' | grep -v ':0$' | tr '\n' ' ')
    [ -n "$m" ] && echo "0:0 1:0 2:0 3:0 4:0 5:0 6:0" > $MSM 2>/dev/null && echo "msm_performance min $m-> 0"
  fi
  for p in /sys/devices/system/cpu/cpufreq/policy*; do
    [ "$(basename $p)" = policy7 ] && continue
    [ "$(cat $p/scaling_governor 2>/dev/null)" = schedutil ] || continue
    lo=$(cat $p/cpuinfo_min_freq); cur=$(cat $p/scaling_min_freq)
    [ "$cur" -gt "$lo" ] 2>/dev/null && echo $lo > $p/scaling_min_freq 2>/dev/null && echo "$(basename $p) floor $cur -> $(cat $p/scaling_min_freq)"
  done
}

case "$1" in
  show) ;;
  unboost) unboost; exit 0 ;;
  normal)
    if [ -f $ORIG ]; then
      # governor first, then the limits it allows
      grep governor $ORIG | while read f v; do echo "$v" > "$f" 2>/dev/null; done
      grep -v governor $ORIG | while read f v; do echo "$v" > "$f" 2>/dev/null; done
    else  # no saved settings: the usual Qualcomm defaults
      echo 0 > $K/force_clk_on 2>/dev/null; echo 0 > $K/force_bus_on 2>/dev/null; echo 0 > $K/force_rail_on 2>/dev/null
      echo msm-adreno-tz > $K/devfreq/governor 2>/dev/null
      echo $(tr ' ' '\n' < $K/devfreq/available_frequencies | grep . | sort -n | head -1) > $K/devfreq/min_freq 2>/dev/null
      echo $(( $(cat $K/num_pwrlevels) - 1 )) > $K/min_pwrlevel 2>/dev/null
      echo 80 > $K/idle_timer 2>/dev/null
      for p in /sys/devices/system/cpu/cpufreq/policy*; do
        echo schedutil > $p/scaling_governor 2>/dev/null
        cat $p/cpuinfo_min_freq > $p/scaling_min_freq 2>/dev/null
      done
    fi
    echo "set GPU and CPUs back to the phone's settings"
    ;;
  *)
    save
    echo performance > $K/devfreq/governor 2>/dev/null
    cat $K/devfreq/max_freq > $K/devfreq/min_freq 2>/dev/null
    echo 0 > $K/default_pwrlevel 2>/dev/null; echo 0 > $K/min_pwrlevel 2>/dev/null; echo 0 > $K/thermal_pwrlevel 2>/dev/null
    # max clock while it runs, but the GPU may rest between model runs (25 ms of every 50 ms): no forced clock / bus /
    # power rail, and it powers down 10 ms after its last work. S20_GPU_FORCE=1 keeps it fully on as before (that
    # was set when the model ran 67 ms; now it has twice its time)
    if [ "$S20_GPU_FORCE" = 1 ]; then
      echo 1 > $K/force_clk_on 2>/dev/null; echo 1 > $K/force_bus_on 2>/dev/null; echo 1 > $K/force_rail_on 2>/dev/null
      echo 1000000 > $K/idle_timer 2>/dev/null
    else
      echo 0 > $K/force_clk_on 2>/dev/null; echo 0 > $K/force_bus_on 2>/dev/null; echo 0 > $K/force_rail_on 2>/dev/null
      echo 10 > $K/idle_timer 2>/dev/null
    fi
    for p in /sys/devices/system/cpu/cpufreq/policy*; do
      if [ "$(basename $p)" = policy7 ] || [ "$S20_CPU_MAX" = 1 ]; then
        echo performance > $p/scaling_governor 2>/dev/null
        cat $p/cpuinfo_max_freq > $p/scaling_min_freq 2>/dev/null
      else  # the phone's governor, from its own lowest clock (it raises the clock when the cores are busy)
        echo schedutil > $p/scaling_governor 2>/dev/null
        cat $p/cpuinfo_min_freq > $p/scaling_min_freq 2>/dev/null
      fi
    done
    # Qualcomm core_ctl parks idle big / prime cores (on the phone core 4 and 7 came and went): a process pinned to
    # core 7 like comma's driving model is then refused or moved. Keep every core of each cluster on while driving
    for c in /sys/devices/system/cpu/cpu*/core_ctl; do
      [ -f $c/max_cpus ] && cat $c/max_cpus > $c/min_cpus 2>/dev/null
    done
    unboost
    echo "set GPU and the prime core to performance, the other CPUs on schedutil"
    ;;
esac
show
