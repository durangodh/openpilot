#!/bin/bash
# In the chroot, next to the HAL camera bridge (autostart camloop, mode hal): keeps the screen app's camera view
# (road.ring) going whenever openpilot's s20camerad is not running (manager mode, offroad preview).
cd /root/openpilot || exit 1
source .venv/bin/activate || exit 1
export S20=1 PYTHONPATH=$PWD
while true; do
  pgrep -f "s20.camerad.s20camerad" > /dev/null || python -m s20.camerad.halpreview
  sleep 2
done
