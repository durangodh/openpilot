#!/bin/bash
# Stage 5 debug: IMAGE=1 (weights and activations as GPU textures, like comma devices) on the a650.
# Compiles the driving model with IMAGE=1, prints the time and every kernel the s20 safety net had to change
# (register spill / too many registers -> lower upcast, or NOOPT). Does not touch the model openpilot uses.
#   bash s20/tests/stage5_image.sh
cd "$(dirname "$0")/../.." || exit 1
source .venv/bin/activate || exit 1
bash s20/apply_patches.sh >/dev/null || exit 1
export PYTHONPATH="$PWD/tinygrad_repo:$PWD"
LOG=/root/s20logs/image1.log; mkdir -p /root/s20logs
pkill -f compile_onnx 2>/dev/null  # a BEAM run would share the GPU
echo "== IMAGE=1 driving model ($(date +%H:%M)), log $LOG"
env DEBUG=1 S20_WAIT_MAX_S=60 S20_REG_LIMIT=${S20_REG_LIMIT:-64} DEV=QCOM:IR3 IMAGE=1 FLOAT16=1 NOLOCALS=1 JIT_BATCH_SIZE=0 \
  OPENPILOT_HACKS=1 python tinygrad_repo/examples/openpilot/compile_onnx.py \
  openpilot/selfdrive/modeld/models/driving_supercombo.onnx /tmp/s20_image1.pkl --out-of-band --benchmark-runs 5 > $LOG 2>&1
echo "== rc=$?  whole model:"
grep -oE "\[[0-9]+/5\] [0-9.]+ ms" $LOG | tail -2
tr '\r' '\n' < $LOG | grep -oE "s20: .*" | sed 's/\x1b\[[0-9;]*m//g' > /root/s20logs/image1_s20.txt
echo "== kernels changed by the safety net: $(grep -c . /root/s20logs/image1_s20.txt)  (NOOPT: $(grep -c NOOPT /root/s20logs/image1_s20.txt))"
echo "== NOOPT kernels (pvt bytes, full regs, half regs, shared):"
grep NOOPT /root/s20logs/image1_s20.txt | sed -E 's/ tried .* -> NOOPT/ -> NOOPT/' | cut -c1-110 | head -25
echo "== full list: /root/s20logs/image1_s20.txt"
