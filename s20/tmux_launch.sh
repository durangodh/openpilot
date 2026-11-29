#!/bin/bash
# openpilot in the tmux session "comma", like the EON: APM's "tmux log" (tmux capture-pane over SSH, which lands in this
# chroot) shows openpilot's output and the build log. Started by s20/android/autostart.sh (pilotloop) in the chroot:
#   bash s20/tmux_launch.sh [manager|demo]   start s20/launch_s20.sh in the session and wait while it runs
#   bash s20/tmux_launch.sh stop             stop it (manager first gets TERM to stop its processes)
# Without tmux (apt failed, no network) launch_s20.sh just runs here as before.
cd "$(dirname "$0")/.." || exit 1
SESSION=comma
LOG=/s20share/log/openpilot.log

stop_session() {
  tmux has-session -t $SESSION 2>/dev/null || return 0
  pane=$(tmux list-panes -t $SESSION -F '#{pane_pid}' 2>/dev/null | head -n 1)
  if [ -n "$pane" ]; then
    kill -TERM -- -"$pane" 2>/dev/null  # the pane's process group: launch_s20.sh / manager and what it started
    for _ in 1 2 3 4 5 6 7 8 9 10; do kill -0 "$pane" 2>/dev/null || break; sleep 1; done
    kill -KILL -- -"$pane" 2>/dev/null
  fi
  tmux kill-session -t $SESSION 2>/dev/null
}

if [ "$1" = stop ]; then
  stop_session
  exit 0
fi

M=${1:-manager}
if ! command -v tmux > /dev/null; then
  echo "tmux_launch: no tmux, installing (for APM's tmux log)"
  DEBIAN_FRONTEND=noninteractive timeout 120 apt-get install -y -q tmux > /dev/null 2>&1
fi
if ! command -v tmux > /dev/null; then
  echo "tmux_launch: still no tmux, running without it"
  exec bash s20/launch_s20.sh "$M"
fi

stop_session
# the pane's output also goes to the log the app's error screen and autostart.sh read
tmux new-session -d -s $SESSION -x 200 -y 50 \
  "bash s20/launch_s20.sh $M 2>&1 | tee -a $LOG; echo \"launch_s20.sh exited (\${PIPESTATUS[0]})\" | tee -a $LOG; sleep 2"
tmux set-option -t $SESSION history-limit 20000 > /dev/null 2>&1
trap 'stop_session; exit 0' TERM INT
echo "tmux_launch: openpilot in tmux session '$SESSION' (APM: tmux log; SSH: tmux a -t $SESSION)"
while tmux has-session -t $SESSION 2>/dev/null; do sleep 2; done
echo "tmux_launch: session ended"
