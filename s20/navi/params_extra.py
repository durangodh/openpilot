"""Settings openpilot's Params does not know (navigation speed control etc.), kept as plain files in the params
directory like any param, so APM (`echo > /data/params/d/<name>`) and the S20 settings app can set them. Each must also
be a PERSISTENT key in openpilot/common/params_keys.h, or manager's clear_all deletes it (s20/tests/test_params_keys.py). Names follow g_blinker where the setting came from there."""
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
  "MadModeEnabled": 1,               # g_blinker buttons: MAIN = steering, SET/RES = longitudinal (s20/controls/mad.py)
  "AutoResumeFromGas": 1,            # MAD: gas resumes longitudinal paused by the brake (>= 30 km/h)
  # stock HUD turn-by-turn over M-CAN (s20/hud/mcan_hud.py, g_blinker McanHud*); McanHudTbt needs a drive restart
  "McanHudTbt": 0, "McanHudClock": 1, "McanHudEta": 1, "McanHudSignalTime": 1, "McanHudLeadGo": 1,
  "McanHudCameraText": 1,
  "S20AlertVolume": 80,              # alert sound volume % in the screen app (comma's sounds; critical ones ramp to 100)
  "S20AlertWarning": 0,              # warning sounds (prompts, pre-alert): off by request, the screen alert stays
  "S20AlertCritical": 0,             # critical alert sounds (take control now, ...): off by request, the screen alert stays
  "ShowCarrotHud": 1,                # g_blinker: the carrot HUD box (bottom left of the driving screen), 0 hides it
  "S20CamFocus": 155,                # main camera focus x100 in the HAL's units (far 143, 3 m 200); 0 = autofocus
  "S20ThermalEngineOff": 0,         # stop Qualcomm's thermal-engine (kernel limits + openpilot's own only, like nPilotOS)
  # carrot's lateral settings (s20/controls/carrot_lat.py); off / as learned by default
  "LateralTorqueCustom": 0, "LateralTorqueAccelFactor": 2780, "LateralTorqueFriction": 98,
  "LateralTorqueKpV": 80, "LateralTorqueKiV": 15, "LateralTorqueKf": 100,
  "SteerRatioRate": 100, "CustomSR": 0, "SteerActuatorDelay": 0, "NNFF": 0,
}
# g_blinker's lane change / NOO / remote / ESP32 blinker settings (s20/glb), names, defaults and ranges as g_blinker
GLB_DEFAULTS = {
  "LaneChangeEnabled": (0, 0, 1), "AutoLaneChangeEnabled": (0, 0, 1), "AutoLaneChangeTimer": (0, 0, 5),
  "AutoLaneChangeSpeed": (50, 0, 100), "LaneChangeNeedTorque": (0, -1, 1),
  "NavigationOnOpenpilot": (0, 0, 1), "NooMode": (0, 0, 3), "NooLaneChangeSpeed": (30, 10, 60), "NooTurnPocket": (1, 0, 1),
  "NooHighwayPrepare": (1000, 0, 2000), "NooLaneChangeDelay": (10, 0, 30), "RemoteLaneChangeDelay": (10, 0, 30),
  "BtRemoteEnabled": (0, 0, 1), "CruiseButtonLongDelay": (40, 30, 150),
  "DhBcanBlinker": (0, 0, 1), "DhBcanBlinkerCancel": (0, 0, 1), "DhBcanBlinkerHold": (0, 0, 1),
  # NOO turn decel / route curve decel / route steering (s20/glb/noo_speed.py, route_steer.py)
  "NooTurnSpeed": (30, 20, 60), "NooTurnEndTime": (6, 2, 12), "NooRouteSteer": (0, 0, 2),
  "TurnVisionControl": (0, 0, 1), "MapTurnSpeedFactor": (90, 50, 150), "AutoCurveSpeedLowerLimit": (30, 5, 80),
  "AutoCurveSpeedDecelRate": (0, 0, 300), "AutoCurveSpeedFactor": (120, 50, 300),
  "LatOffsetCm": (0, -15, 15),  # dragonpilot dp_lat_offset_cm: + left (s20/controls/lat_offset.py)
}
# the Remote HUD app's settings, names / defaults / ranges as g_blinker (selfdrive/apilot.json group S20HUD); they ride in
# every HUD packet (s20/hud/remote_hud.py), the map scales and the navi layout in navid's discovery broadcast
HUD_DEFAULTS = {
  "EonClusterHudFps": (10, 0, 15), "EonClusterHudMapFps": (3, 2, 5),
  "EonClusterHudBrightness": (0, 0, 100), "EonClusterHudDayBrightness": (65, 1, 100),
  "EonClusterHudNightBrightness": (35, 1, 100), "EonClusterHudJpegQuality": (55, 20, 95),
  "EonClusterHudOutputMode": (1, 1, 3), "EonClusterHudLayoutMode": (1, 1, 2), "EonClusterHudNaviLayout": (0, 0, 2),
  "EonClusterHudMapScaleTmap": (70, 30, 200), "EonClusterHudMapScaleKakao": (70, 30, 200),
  "EonClusterHudMapScaleNaver": (70, 30, 200),
  "EonClusterHudGuardrail": (1, 0, 1), "EonClusterHudHaze": (55, 0, 100), "EonClusterHudRoadZ": (100, -300, 300),
  "EonClusterHudPitchDyn": (60, 0, 200), "EonClusterHudViewPitch": (0, -50, 50), "EonClusterHudTmapIcon": (0, 0, 1),
  "EonClusterHudJunction": (2, 0, 2), "EonClusterHudScreenMode": (1, 1, 3), "EonClusterHudInfoBox": (1, 1, 2),
  "EonClusterHudTheme": (0, 0, 2), "EonClusterHudOrientation": (0, 0, 2), "EonClusterHudMirror": (0, 0, 1),
  "EonClusterHudPathFlip": (0, 0, 1), "EonClusterHudLanguage": (0, 0, 1), "EonClusterHudRadarInfo": (4, 0, 4),
  "EonClusterHudNavRoute": (1, 0, 1),
}
RANGES = {"S20NaviApp": (0, 4), "S20NaviSpeedCtrl": (0, 1), "AutoNaviSpeedCtrlEnd": (3, 20), "AutoNaviSpeedBumpTime": (1, 10),
          "AutoNaviSpeedBumpSpeed": (10, 60), "AutoNaviSpeedSafetyFactor": (80, 120), "AutoNaviSectionBoost": (0, 30),
          "AutoNaviSpeedDecelRate": (20, 300), "AutoNaviSpeedReleaseDist": (0, 100), "S20Hud": (0, 1),
          "MadModeEnabled": (0, 1), "AutoResumeFromGas": (0, 1), "McanHudTbt": (0, 1), "McanHudClock": (0, 1),
          "McanHudEta": (0, 1), "McanHudSignalTime": (0, 1), "McanHudLeadGo": (0, 1), "McanHudCameraText": (0, 1), "S20AlertVolume": (20, 100), "S20AlertCritical": (0, 1), "S20AlertWarning": (0, 1), "ShowCarrotHud": (0, 1), "S20CamFocus": (0, 300), "S20ThermalEngineOff": (0, 1),
          "LateralTorqueCustom": (0, 1), "LateralTorqueAccelFactor": (500, 5000), "LateralTorqueFriction": (0, 300),
          "LateralTorqueKpV": (10, 300), "LateralTorqueKiV": (0, 100), "LateralTorqueKf": (50, 200),
          "SteerRatioRate": (30, 200), "CustomSR": (0, 300), "SteerActuatorDelay": (0, 100), "NNFF": (0, 1)}
for _k, (_d, _lo, _hi) in (HUD_DEFAULTS | GLB_DEFAULTS).items():
  DEFAULTS[_k], RANGES[_k] = _d, (_lo, _hi)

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
