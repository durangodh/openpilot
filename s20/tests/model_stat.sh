#!/bin/bash
# Read-only: how the running openpilot's driving model is doing (does not start or stop anything).
#   bash /root/openpilot/s20/tests/model_stat.sh [seconds=20]
cd "$(dirname "$0")/../.." || exit 1
source .venv/bin/activate || exit 1
export S20=1 PYTHONPATH=$PWD
python - "${1:-20}" <<'PY'
import sys, time
from openpilot.cereal import messaging
secs = float(sys.argv[1])
sm = messaging.SubMaster(["narrowRoadCameraState", "wideRoadCameraState", "modelV2"])
n = {"narrowRoadCameraState": 0, "wideRoadCameraState": 0, "modelV2": 0}
ex, drop = [], []
print(f"measuring {secs:.0f} s ...")
t0 = time.monotonic()
while time.monotonic() - t0 < secs:
  sm.update(100)
  for k in n: n[k] += sm.updated[k]
  if sm.updated["modelV2"]:
    ex.append(sm["modelV2"].modelExecutionTime * 1000); drop.append(sm["modelV2"].frameDropPerc)
dt = time.monotonic() - t0
print(f"road camera {n['narrowRoadCameraState'] / dt:.1f} Hz, wide camera {n['wideRoadCameraState'] / dt:.1f} Hz, model {n['modelV2'] / dt:.1f} Hz")
if ex:
  print(f"model run {sum(ex) / len(ex):.1f} ms avg / {max(ex):.1f} ms max, frame drop {max(drop):.1f} % max")
  ok = n["modelV2"] / dt > 19 and max(drop) <= 1
  print("OK" if ok else "SLOW: the model is not keeping up (frame drop > 1 % gives 'Driving Model Lagging')")
else:
  print("no modelV2: openpilot (demo or driving) is not running")
PY
