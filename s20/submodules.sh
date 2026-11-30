#!/bin/bash
# Submodules (opendbc, panda, tinygrad, ...) at the commits this checkout records, after a git pull (which leaves
# them where they were). Nothing to do (and no network) when they already are. The S20 patches in them are taken
# out first (checkout) and put back by s20/apply_patches.sh.
cd "$(dirname "$0")/.." || exit 1
git submodule status | grep -q '^[+-]' || exit 0
echo "submodules: $(git submodule status | grep '^[+-]' | awk '{print $2}' | tr '\n' ' ')-> this commit"
git submodule foreach -q 'git checkout -q -- . 2>/dev/null; true'
timeout 600 git -c http.lowSpeedLimit=1000 -c http.lowSpeedTime=60 submodule update --init --depth 1 -q || exit 1
git submodule status | grep -q '^[+-]' && { echo "submodules: still not at this commit"; exit 1; }
echo "submodules: ok"
