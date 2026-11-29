"""
Which openpilot alert sound the S20 screen app plays (soundd is off on the S20: Android owns the audio). The app plays
comma's own wavs (copied to /s20share/sounds by launch_s20.sh) with soundd's rules (AlertSound.java); this picks the
sound like soundd.get_audible_alert: selfdriveState.alertSound, and when selfdriveState stops coming while engaged,
warningImmediateSystem for up to 10 s after SELFDRIVE_STATE_TIMEOUT (check_selfdrive_timeout_alert).
"""
import time

SELFDRIVE_STATE_TIMEOUT = 5.0  # soundd


def alert_sound(sm, now: float | None = None) -> str:
  if not sm.seen["selfdriveState"]:
    return "none"
  now = time.monotonic() if now is None else now
  missing = now - sm.recv_time["selfdriveState"]
  if missing > SELFDRIVE_STATE_TIMEOUT:
    return "warningImmediateSystem" if sm["selfdriveState"].enabled and missing - SELFDRIVE_STATE_TIMEOUT < 10 else "none"
  return str(sm["selfdriveState"].alertSound)
