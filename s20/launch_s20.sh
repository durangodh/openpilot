#!/bin/bash
# openpilot on the Galaxy S20 FE, inside the Ubuntu chroot. Started at boot by s20/android/autostart.sh (Android side).
#   bash s20/launch_s20.sh            manager: openpilot like a comma 3 (offroad home screen, onroad with the panda + car)
#   bash s20/launch_s20.sh demo       no panda: camera + driving model (demo car) + screen data, to test the screen
cd "$(dirname "$0")/.." || exit 1
source launch_env.sh
source .venv/bin/activate || { echo "launch_s20: no .venv, run s20/build.sh first"; exit 1; }
# submodules at this commit and the S20 patches in them: only after a change (git pull); the git work took ~1-2 s of
# every boot. /root/.s20_prepared holds the commit both were last done for.
PREP=/root/.s20_prepared
if [ "$(cat $PREP 2>/dev/null)" != "$(git rev-parse HEAD 2>/dev/null)" ]; then
  ok=1
  bash s20/submodules.sh || { ok=0; echo "launch_s20: WARN submodules not at this commit (no internet?)"; }  # after a git pull
  bash s20/apply_patches.sh > /dev/null || { ok=0; echo "launch_s20: WARN s20 patches did not apply"; }
  [ $ok = 1 ] && git rev-parse HEAD > $PREP
fi
export S20=1 PYTHONPATH=$PWD S20_MODE=${1:-manager}
# comma's alert sounds for the screen app (it plays them, soundd is off): only real wavs, not git-lfs pointers
mkdir -p /s20share/sounds
for f in openpilot/selfdrive/assets/sounds/*.wav; do
  head -c 4 "$f" 2>/dev/null | grep -q RIFF && cp -u "$f" /s20share/sounds/ && chmod 644 "/s20share/sounds/$(basename "$f")"
done

# Build (scons) after an update: the update button only pulls, and the native parts (params keys, cereal, panda firmware,
# ...) need it. Skipped when this commit was already built. A failed build stops here: the error stays on the screen
# (op_error.txt) and in this tmux pane (APM "tmux log") until the next update / restart.
BUILT=/root/.s20_built
head=$(git rev-parse HEAD 2>/dev/null)
if [ -f /root/.s20_clean_build ]; then  # settings -> 장치 -> 전체 재빌드
  echo "launch_s20: $(date '+%F %T') full rebuild: scons -c"
  S20=1 scons -c > /s20share/log/build_clean.log 2>&1
  rm -f /root/.s20_clean_build $BUILT
fi
if [ -n "$head" ] && [ "$(cat $BUILT 2>/dev/null)" != "$head" ]; then
  echo "launch_s20: $(date '+%F %T') building $head (scons -j4; log /s20share/log/build.log)"
  start=$(date +%s)
  printf '%s\n0\n' "$start" > /s20share/building.txt; chmod 644 /s20share/building.txt
  # scons prints "progress: N" (SConstruct, not a tty): the percent goes to building.txt for the screen
  # ("업데이트 적용 중 (빌드 50%)") and once per percent into this pane; the rest as it is (APM "tmux log")
  last=-1
  # stopped from outside while building (restart, mode change, update ...): say so, and no stale "building" for the app
  trap 'echo "launch_s20: build interrupted (stopped from outside, see stop_reason.txt)"; rm -f /s20share/building.txt; exit 143' TERM INT
  S20=1 scons -j4 2>&1 | tee /s20share/log/build.log | while IFS= read -r line; do
    case "$line" in
      progress:*)
        p=${line#progress: }; p=${p%%.*}
        if [ "$p" != "$last" ]; then
          last=$p
          printf '%s\n%s\n' "$start" "$p" > /s20share/building.tmp && mv -f /s20share/building.tmp /s20share/building.txt
          echo "launch_s20: build $p%"
        fi ;;
      *) echo "$line" ;;
    esac
  done
  rc=${PIPESTATUS[0]}
  trap - TERM INT
  rm -f /s20share/building.txt
  if [ $rc -ne 0 ] || ! grep -q "scons: done building targets" /s20share/log/build.log; then
    echo "launch_s20: BUILD FAILED ($head). Last lines of /s20share/log/build.log:"
    tail -n 40 /s20share/log/build.log
    while true; do  # keep the error on the app's screen (it shows errors up to 60 s old) until update / restart
      { date +%s; echo "[build] $head"; grep -E "error|Error" /s20share/log/build.log | tail -n 12; echo "---"; tail -n 20 /s20share/log/build.log; } \
        > /s20share/op_error.tmp 2>/dev/null
      chmod 644 /s20share/op_error.tmp; mv -f /s20share/op_error.tmp /s20share/op_error.txt
      sleep 30
    done
  fi
  echo "$head" > $BUILT
  echo "launch_s20: build done"
fi
# for the app (settings -> S20 -> 업데이트): "<epoch> <commit>" of the last good build; the chroot's /root is not readable there
if [ -n "$head" ] && [ "$(cat $BUILT 2>/dev/null)" = "$head" ] && [ "$(cut -d' ' -f2 /s20share/built.txt 2>/dev/null)" != "$head" ]; then
  printf '%s %s\n' "$(stat -c %Y $BUILT)" "$head" > /s20share/built.txt; chmod 644 /s20share/built.txt
fi
export S20_BUS1_MCAN=${S20_BUS1_MCAN:-1}  # this car: panda bus 1 is M-CAN (not radar points); 0 for a stock wiring

# the camera bridge (s20cam, Android side) makes road.ring; s20camerad waits for fresh frames itself
# (HAL bridge mode: s20camerad itself writes road.ring, for the screen app, and connects to the bridge directly)
[ "$(cat /s20share/cam_active.txt 2>/dev/null)" = hal ] || for i in $(seq 60); do [ -f /s20share/road.ring ] && break; sleep 1; done
# wide.ring: only with the ultra-wide toggle; s20camerad publishes it only while it is being written (a stale one is skipped)
echo "launch_s20: $(date '+%F %T') mode $S20_MODE"
echo "openpilot_launch $(cut -d' ' -f1 /proc/uptime)" >> /s20share/boot_marks 2>/dev/null

case "$S20_MODE" in
  demo)
    trap 'kill $(jobs -p) 2>/dev/null' EXIT INT TERM
    python -m s20.camerad.s20camerad &
    python -m openpilot.selfdrive.modeld.modeld --demo &
    python -m s20.ui.s20uid &
    wait -n
    echo "launch_s20: a demo process exited"
    exit 1
    ;;
  *)
    # no comma connect registration on the S20: skip it (it would wait for the network)
    python -c "
from openpilot.common.params import Params
p = Params()
if p.get('DongleId') is None:
  p.put('DongleId', 'UnregisteredDevice')
if p.get('IsMetric') is None:  # km/h unless changed in the settings
  p.put_bool('IsMetric', True)"
    # main() directly: the __main__ path opens an error window on a display the S20 does not have
    exec python -c "from openpilot.system.manager.manager import main; main()"
    ;;
esac
