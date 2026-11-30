#!/bin/bash
# Why the driving model is not on core 7 (read-only, plus one taskset try on modeld that it puts back): its threads'
# allowed cores, the cpusets, core 7's state, and whether pinning by hand holds.
#   bash /root/openpilot/s20/tests/core7.sh      (openpilot running, demo or onroad)
pid=$(pgrep -f "selfdrive[./]modeld[./]modeld" | head -n 1)
[ -z "$pid" ] && { echo "modeld is not running (demo mode first)"; exit 1; }
echo "modeld pid $pid, cpuset $(grep -m1 cpuset /proc/$pid/cgroup | cut -d: -f3)"
echo "---- threads: allowed cores (first 8)"
for t in /proc/$pid/task/*; do echo "  $(cat $t/comm 2>/dev/null): $(grep Cpus_allowed_list $t/status | cut -f2)"; done | head -n 8
echo "---- core_ctl (parks idle cores; perf.sh keeps all on while driving: min = max)"
for c in /sys/devices/system/cpu/cpu*/core_ctl; do
  [ -f $c/min_cpus ] && echo "  $(basename $(dirname $c)): min $(cat $c/min_cpus) max $(cat $c/max_cpus) active $(cat $c/active_cpus 2>/dev/null)"
done
echo "---- by hand: modeld to core 7, read back after 2 s"
before=$(taskset -pc $pid | sed 's/.*: //')
taskset -pc 7 $pid 2>&1 | tail -n 1
sleep 2
echo "  now: $(taskset -pc $pid | sed 's/.*: //')"
taskset -pc "$before" $pid > /dev/null 2>&1
echo "---- modeld's own message, if any"
grep -h "s20 realtime" /s20share/log/openpilot.log 2>/dev/null | tail -n 3
