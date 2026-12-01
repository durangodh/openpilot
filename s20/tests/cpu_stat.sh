#!/bin/bash
# Read-only: what keeps the CPU busy (and hot). Per-process CPU use, per-core load and clock, and the kernel's boost
# settings, sampled over a few seconds. Run while openpilot drives (demo or onroad).
#   bash /root/openpilot/s20/tests/cpu_stat.sh [seconds=10]
python3 - "${1:-10}" <<'PY'
import glob, os, sys, time
secs = float(sys.argv[1])
HZ = os.sysconf("SC_CLK_TCK")
NCPU = os.cpu_count() or 8

def rd(f):
  try:
    with open(f) as fh: return fh.read().strip()
  except OSError: return None

def procs():
  out = {}
  for d in glob.glob("/proc/[0-9]*"):
    s = rd(d + "/stat")
    if not s: continue
    try:
      name = s[s.index("(") + 1:s.rindex(")")]
      f = s[s.rindex(")") + 2:].split()
      out[int(d[6:])] = (name, int(f[11]) + int(f[12]))
    except (ValueError, IndexError):
      pass
  return out

def cores():
  out = {}
  for line in (rd("/proc/stat") or "").splitlines():
    if line.startswith("cpu") and line[3:4].isdigit():
      f = line.split(); v = list(map(int, f[1:8]))
      out[int(f[0][3:])] = (sum(v), v[3] + v[4])  # total, idle + iowait
  return out

def cmd(pid):
  c = (rd(f"/proc/{pid}/cmdline") or "").replace("\0", " ").strip()
  return c[:60] if c else ""

print(f"measuring {secs:.0f} s ...")
p0, c0, t0 = procs(), cores(), time.monotonic()
freq = {}  # policy -> list of clocks
while time.monotonic() - t0 < secs:
  for pol in glob.glob("/sys/devices/system/cpu/cpufreq/policy*"):
    v = rd(pol + "/scaling_cur_freq")
    if v: freq.setdefault(os.path.basename(pol), []).append(int(v) // 1000)
  time.sleep(0.25)
p1, c1, dt = procs(), cores(), time.monotonic() - t0

print("\ncore  load")
for c in sorted(c1):
  if c in c0:
    tot, idle = c1[c][0] - c0[c][0], c1[c][1] - c0[c][1]
    print(f"cpu{c}  {100 * (tot - idle) / max(tot, 1):5.0f} %")
print("\nclock (avg / max of the samples, MHz)")
for pol, v in sorted(freq.items()):
  mx = rd(f"/sys/devices/system/cpu/cpufreq/{pol}/cpuinfo_max_freq")
  mn = rd(f"/sys/devices/system/cpu/cpufreq/{pol}/scaling_min_freq")
  gov = rd(f"/sys/devices/system/cpu/cpufreq/{pol}/scaling_governor")
  print(f"{pol}: {gov}, {sum(v) // len(v)} / {max(v)} (top {int(mx) // 1000 if mx else '?'}, floor {int(mn) // 1000 if mn else '?'})")

use = []
for pid, (name, t) in p1.items():
  if pid in p0 and p0[pid][0] == name:
    pct = 100 * (t - p0[pid][1]) / HZ / dt
    if pct >= 1: use.append((pct, pid, name))
use.sort(reverse=True)
print(f"\nprocess CPU use (100 % = one core, {NCPU} cores)")
for pct, pid, name in use[:15]:
  print(f"{pct:5.0f} %  {pid:<6} {name:<16} {cmd(pid)}")
print(f"total {sum(u[0] for u in use):.0f} %")

print("\nboost settings")
for f in ["/proc/sys/kernel/sched_boost", "/sys/module/msm_performance/parameters/cpu_min_freq", "/proc/sys/kernel/sched_util_clamp_min",
          "/proc/sys/kernel/sched_util_clamp_min_rt_default"]:
  v = rd(f)
  if v is not None: print(f"{os.path.basename(f)}: {v}")
for g in sorted(glob.glob("/dev/stune/*/schedtune.boost") + glob.glob("/dev/stune/schedtune.boost") +
                glob.glob("/dev/cpuctl/*/cpu.uclamp.min") + glob.glob("/dev/cpuset/top-app/cpus")):
  print(f"{g}: {rd(g)}")
PY
