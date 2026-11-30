#!/bin/bash
# Read-only: which cores and scheduling each openpilot process got (comma's core layout on the S20 FE: little 0-3,
# big 4-6, prime 7). Run while openpilot drives (demo or onroad).
#   bash /root/openpilot/s20/tests/core_stat.sh
printf "%-16s %-8s %-12s %s\n" process pid cores scheduling
for p in modeld controlsd card selfdrived plannerd radard pandad paramsd locationd calibrationd torqued lagd loggerd; do
  pid=$(pgrep -f "$p" | head -n 1)
  [ -z "$pid" ] && { printf "%-16s %s\n" "$p" "not running"; continue; }
  cores=$(taskset -pc "$pid" 2>/dev/null | sed 's/.*: //')
  sch=$(chrt -p "$pid" 2>/dev/null | tr '\n' ' ' | sed "s/pid $pid's current //g")
  printf "%-16s %-8s %-12s %s\n" "$p" "$pid" "$cores" "$sch"
done
grep -h "s20 realtime\|s20: .* refused" /s20share/log/openpilot.log 2>/dev/null | tail -n 5
