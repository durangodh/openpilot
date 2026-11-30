#!/bin/bash
# Read-only: which cores and scheduling each openpilot process got (comma's core layout on the S20 FE: little 0-3,
# big 4-6, prime 7) and its Android cpuset. Run while openpilot drives (demo or onroad; demo runs only some).
#   bash /root/openpilot/s20/tests/core_stat.sh
printf "%-13s %-7s %-6s %-11s %s\n" process pid cores scheduling cpuset
for p in modeld controlsd card selfdrived plannerd radard pandad paramsd locationd calibrationd torqued lagd loggerd; do
  # openpilot's own processes only (a plain match also found Android's sdcard for "card")
  pid=$(pgrep -f "selfdrive[./].*$p|system[./].*$p|^\./$p|^$p\$" | head -n 1)
  [ -z "$pid" ] && pid=$(pgrep -x "$p" | head -n 1)
  [ -z "$pid" ] && { printf "%-13s %s\n" "$p" "-"; continue; }
  cores=$(taskset -pc "$pid" 2>/dev/null | sed 's/.*: //')
  pol=$(chrt -p "$pid" 2>/dev/null | head -n 1 | sed 's/.*policy: //')
  pri=$(chrt -p "$pid" 2>/dev/null | sed -n 2p | sed 's/.*priority: //')
  cs=$(grep -m1 cpuset /proc/$pid/cgroup 2>/dev/null | cut -d: -f3)
  printf "%-13s %-7s %-6s %-11s %s\n" "$p" "$pid" "$cores" "${pol#SCHED_} $pri" "${cs:-?}"
done
echo "(- : not running; demo mode runs only the model and a few others)"
grep -h "top-app cpuset\|s20 realtime\|s20: .* refused" /s20share/log/openpilot.log 2>/dev/null | tail -n 5
