"""
The navigation speed cap in openpilot's longitudinal planner (S20 only; S20NaviSpeedCtrl, off by default).

Every planner cycle (20 Hz): the guide file from s20navid -> speed_events -> NaviSpeed.cap. With the setting on and
openpilot longitudinal control, the cruise speed is lowered to the cap and, while it is, the cruise deceleration
bound widens from master's -0.5 m/s^2 to -(planned decel + 0.2) clipped to [-2.5, -1.2] (g_blinker
longitudinal_limits) so the car follows the planned profile. What the limiter sees always goes to
/dev/shm/s20navi_ctrl.json for the screen (s20uid), also with the setting off.
"""
import json, os, time

from s20.navi import params_extra
from s20.navi.speed import GuideReader, NaviSpeed, speed_events

CTRL_FILE = os.path.join(os.getenv("S20_NAVI_DIR", "/dev/shm"), "s20navi_ctrl.json")


class NaviPlannerHook:
  def __init__(self):
    self.settings = params_extra.values()
    self.speed = NaviSpeed(self.settings)
    self.guide = GuideReader()
    self.last_settings = self.last_write = 0.0
    from s20.glb.noo_speed import NooSpeed
    self.noo = NooSpeed()  # g_blinker NOO turn decel / route curve decel
    from s20.glb.vision_curve import VisionCurveCap
    self.vision = VisionCurveCap()  # g_blinker camera curve decel (TurnVisionControl)

  def apply(self, v_cruise: float, v_ego: float, op_long: bool, a_cruise_min: float, brake_pressed: bool = False,
            sm=None):
    """-> (v_cruise m/s, cruise accel lower bound m/s^2); sm: plannerd's SubMaster (modelV2, carState) for the curve"""
    now = time.monotonic()
    if now - self.last_settings > 1.0:
      self.last_settings = now
      self.settings = params_extra.values()
      self.speed.set(self.settings)
    try:
      ev = speed_events(self.guide.read(), time.time())
      cap_kph, decel, info = self.speed.cap(ev, v_ego, now)
    except Exception:
      cap_kph, decel, info = None, 0.0, {}
    active = bool(self.settings["S20NaviSpeedCtrl"]) and op_long and cap_kph is not None and cap_kph / 3.6 < v_cruise
    if active:
      v_cruise = cap_kph / 3.6
      a_cruise_min = min(a_cruise_min, max(-2.5, min(-1.2, -(decel + 0.2))))
    # g_blinker NOO turn / route curve decel (their own settings, openpilot longitudinal only)
    try:
      noo_kph, noo_decel, noo_src = self.noo.cap(v_ego, brake_pressed)
    except Exception:
      noo_kph, noo_decel, noo_src = None, 0.0, ""
    if op_long and noo_kph is not None and noo_kph / 3.6 < v_cruise:
      v_cruise = noo_kph / 3.6
      a_cruise_min = min(a_cruise_min, max(-2.5, min(-1.2, -(noo_decel + 0.2))))
      info = dict(info, noo_source=noo_src, noo_kph=round(noo_kph, 1))
      active = True
    # g_blinker camera curve decel: the model's path ahead (TurnVisionControl, openpilot longitudinal only)
    try:
      if sm is not None:
        model_ok = bool(sm.valid.get("modelV2", True) and sm.alive.get("modelV2", True))
        vis_kph, vis_decel = self.vision.cap(sm["modelV2"], model_ok, v_ego, float(sm["carState"].aEgo))
      else:
        vis_kph, vis_decel = None, 0.0
    except Exception:
      vis_kph, vis_decel = None, 0.0
    if vis_kph is not None:
      info = dict(info, vision_kph=round(vis_kph, 1))
    if op_long and vis_kph is not None and vis_kph / 3.6 < v_cruise:
      v_cruise = vis_kph / 3.6
      a_cruise_min = min(a_cruise_min, max(-2.5, min(-1.2, -(vis_decel + 0.2))))
      info = dict(info, noo_source="vision", noo_kph=round(vis_kph, 1))
      active = True
    if now - self.last_write > 0.25:
      self.last_write = now
      try:
        with open(CTRL_FILE + ".tmp", "w") as f:
          json.dump(dict(info, active=active, enabled=bool(self.settings["S20NaviSpeedCtrl"]), t=time.time()), f)
        os.replace(CTRL_FILE + ".tmp", CTRL_FILE)
      except OSError:
        pass
    return v_cruise, a_cruise_min
