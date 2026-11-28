#!/bin/bash
# Stage 5 check: the IMAGE=1 build (/tmp/s20_image1.pkl from stage5_image.sh) against the model openpilot uses now.
#   bash s20/tests/stage5_compare.sh [a.pkl] [b.pkl]
cd "$(dirname "$0")/../.." || exit 1
source .venv/bin/activate || exit 1
bash s20/apply_patches.sh >/dev/null || exit 1
export PYTHONPATH="$PWD/tinygrad_repo:$PWD"
A=${1:-/tmp/s20_image1.pkl}; B=${2:-openpilot/selfdrive/modeld/models/driving_tinygrad.pkl}
[ -f "$A" ] || { echo "no $A: run bash s20/tests/stage5_image.sh first"; exit 1; }
env DEV=QCOM:IR3 OPENPILOT_HACKS=1 S20_WAIT_MAX_S=60 python s20/tests/stage5_compare.py "$A" "$B" 2>&1 | grep -E "^seed|RESULT|Error|error" | tail -20
