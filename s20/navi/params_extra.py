"""Settings openpilot's Params does not know (navigation speed control etc.), kept as plain files in the params
directory like any param, so APM (`echo > /data/params/d/<name>`) and the S20 settings app can set them without
adding keys to params_keys.h. Names follow g_blinker where the setting came from there."""
import os

DEFAULTS = {
  "S20NaviApp": 4,                   # nav app accepted: 0 none, 1 TMAP, 2 NAVER, 3 Kakao, 4 any (the one sending)
  "S20NaviSpeedCtrl": 0,             # slow down for speed cameras / bumps / section enforcement (openpilot long only)
  "AutoNaviSpeedCtrlEnd": 7,         # s before a camera to be at its limit (3..20)
  "AutoNaviSpeedBumpTime": 1,        # s before a speed bump to be at the bump speed (>= 2 used)
  "AutoNaviSpeedBumpSpeed": 35,      # km/h over a speed bump
  "AutoNaviSpeedSafetyFactor": 105,  # % of the camera / section limit aimed at
  "AutoNaviSectionBoost": 10,        # km/h allowed above the section limit while the average is low (0 off)
  "AutoNaviSpeedDecelRate": 80,      # deceleration toward a camera, 0.01 m/s^2
  "AutoNaviSpeedReleaseDist": 0,     # m before a camera where its limit stops (0: at the camera)
  "S20Hud": 0,                       # send openpilot's data to the S20 HUD phone's Remote HUD app (s20/hud)
}
RANGES = {"S20NaviApp": (0, 4), "S20NaviSpeedCtrl": (0, 1), "AutoNaviSpeedCtrlEnd": (3, 20), "AutoNaviSpeedBumpTime": (1, 10),
          "AutoNaviSpeedBumpSpeed": (10, 60), "AutoNaviSpeedSafetyFactor": (80, 120), "AutoNaviSectionBoost": (0, 30),
          "AutoNaviSpeedDecelRate": (20, 300), "AutoNaviSpeedReleaseDist": (0, 100), "S20Hud": (0, 1)}

_dir = None


def params_dir() -> str:
  global _dir
  if _dir is None:
    try:
      from openpilot.common.params import Params
      _dir = Params().get_param_path()
    except Exception:
      _dir = os.path.expanduser("~/.comma/params/d")
  return _dir


def get_int(key: str, d: str | None = None) -> int:
  default = DEFAULTS[key]
  try:
    with open(os.path.join(d or params_dir(), key)) as f:
      v = int(float(f.read().strip()))
  except (OSError, ValueError):
    return default
  lo, hi = RANGES.get(key, (v, v))
  return max(lo, min(hi, v))


def put_int(key: str, value: int, d: str | None = None) -> None:
  lo, hi = RANGES[key]
  path = os.path.join(d or params_dir(), key)
  with open(path + ".tmp", "w") as f:
    f.write(str(max(lo, min(hi, int(value)))))
  os.replace(path + ".tmp", path)


def values(d: str | None = None) -> dict:
  return {k: get_int(k, d) for k in DEFAULTS}


def get_raw_int(key: str, default: int, lo: int, hi: int, d: str | None = None) -> int:
  """any plain param file (e.g. the HUD's EonClusterHud* settings), clamped; default when missing"""
  try:
    with open(os.path.join(d or params_dir(), key)) as f:
      v = int(float(f.read().strip()))
  except (OSError, ValueError):
    v = default
  return max(lo, min(hi, v))
