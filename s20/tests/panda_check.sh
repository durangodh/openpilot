#!/bin/bash
# First check with the panda in the car, read only (see panda_check.py). Ignition on, openpilot running (manager mode):
#   bash /root/openpilot/s20/tests/panda_check.sh [seconds=10]
cd "$(dirname "$0")/../.." || exit 1
source .venv/bin/activate || exit 1
export S20=1 PYTHONPATH=$PWD
python s20/tests/panda_check.py "$@"
