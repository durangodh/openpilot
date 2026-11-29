#!/bin/bash
# Read-only: is the phone GPS reaching openpilot? (the app's gps.json, then gpsLocationExternal from s20gpsd)
#   bash /root/openpilot/s20/tests/gps_stat.sh [seconds=5]
cd "$(dirname "$0")/../.." || exit 1
source .venv/bin/activate || exit 1
export S20=1 PYTHONPATH=$PWD
echo "---- Android side"
rm -f /s20share/gpscheck.txt; mkdir -p /s20share/rootcmd && echo gpscheck > /s20share/rootcmd/$(date +%s%N).cmd
for i in $(seq 1 50); do [ -f /s20share/gpscheck.txt ] && break; sleep 0.1; done
cat /s20share/gpscheck.txt 2>/dev/null || echo "(no answer from autostart.sh cmdloop)"
echo "---- s20gpsd: $(pgrep -f s20.sensord.s20gpsd > /dev/null && echo running || echo 'NOT running')"
echo "---- satellites (/s20share/gps_status.json: seen, heard = with signal, used in fix, best signal dB-Hz; ~30+ good, <20 indoors)"
if [ -f /s20share/gps_status.json ]; then echo "written $(( $(date +%s) - $(stat -c %Y /s20share/gps_status.json) )) s ago"; cat /s20share/gps_status.json; echo
else echo "missing: the GNSS engine has reported nothing (not started?)"; fi
echo "---- /s20share/gps.json (from the screen app)"
if [ -f /s20share/gps.json ]; then
  echo "written $(( $(date +%s) - $(stat -c %Y /s20share/gps.json) )) s ago"; cat /s20share/gps.json; echo
else
  echo "missing: no fix yet (indoors?), or the app has no location permission (autostart.sh restart grants it)"
fi
python - "${1:-5}" <<'PY'
import sys, time
from openpilot.cereal import messaging
secs = float(sys.argv[1])
sm = messaging.SubMaster(["gpsLocationExternal"])
n, t0 = 0, time.monotonic()
while time.monotonic() - t0 < secs:
  sm.update(100); n += sm.updated["gpsLocationExternal"]
g = sm["gpsLocationExternal"]
print(f"---- gpsLocationExternal: {n / secs:.1f} Hz")
if n:
  print(f"fix {g.hasFix}, {g.satelliteCount} satellites, {g.latitude:.6f} {g.longitude:.6f}, "
        f"accuracy {g.horizontalAccuracy:.1f} m, speed {g.speed * 3.6:.1f} km/h, bearing {g.bearingDeg:.0f}")
else:
  print("nothing: is openpilot (s20gpsd) running?")
PY
