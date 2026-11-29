"""
g_blinker's NOO turn decel and route-curve decel (cruise_helper.py, 2026-11-21), as a speed cap for the S20 planner
hook (s20/navi/planner_hook.py):
  - NOO turn: NavigationOnOpenpilot with NooMode 0 or 3, not while braking: speed_limits_kph(NooTurnSpeed,
    NooTurnEndTime, NOO_TURN_DECEL) for the current and the next maneuver ("noo")
  - route curve: TurnVisionControl with NOO on: cached_map_curve_speed_kph(MapTurnSpeedFactor,
    AutoCurveSpeedLowerLimit, AutoCurveSpeedDecelRate) from the route polyline ("route"). The camera (model
    path) curve decel of the same setting is s20/glb/vision_curve.py.
The functions are g_blinker's NavigationRouteData (s20/glb/navigation_route.py) unchanged.
"""
import time

from s20.glb.navigation_route import NavigationRouteData

NOO_TURN_DECEL = 1.2  # g_blinker cruise_helper


def _clip(v, lo, hi):
  return max(lo, min(hi, v))


class NooSpeed:
  def __init__(self, route=None, params=None):
    self.route = route if route is not None else NavigationRouteData()
    self.params = params
    self.next_read = 0.0
    self.s = {}

  def _read(self):
    now = time.monotonic()
    if now < self.next_read:
      return
    self.next_read = now + 1.0
    try:
      if self.params is None:
        from s20.glb.params import Params
        self.params = Params()
      p = self.params

      def num(k, d):
        try:
          return int(float(p.get(k, encoding="utf8") or d))
        except (TypeError, ValueError):
          return d
      curve_decel = num("AutoCurveSpeedDecelRate", 0)
      self.s = {
        "noo": p.get_bool("NavigationOnOpenpilot"), "mode": _clip(num("NooMode", 0), 0, 3),
        "turn_speed": _clip(num("NooTurnSpeed", 30), 20, 80), "end_time": float(_clip(num("NooTurnEndTime", 6), 1, 20)),
        "curve": p.get_bool("TurnVisionControl"), "factor": _clip(num("MapTurnSpeedFactor", 90), 50, 150) * 0.01,
        "lower": _clip(num("AutoCurveSpeedLowerLimit", 30), 5, 80),
        # 0: like the camera decel (AutoNaviSpeedDecelRate), as g_blinker
        "curve_decel": (_clip(curve_decel, 10, 300) if curve_decel > 0 else _clip(num("AutoNaviSpeedDecelRate", 80), 10, 300)) * 0.01,
      }
    except Exception:
      self.s = {}

  def cap(self, v_ego, brake_pressed):
    """-> (limit km/h or None, planned decel m/s^2, source "noo" / "route" / "")"""
    self._read()
    s = self.s
    if not s or not s["noo"]:
      return None, 0.0, ""
    turn = s["mode"] in (0, 3) and not brake_pressed
    if not (turn or s["curve"]):
      return None, 0.0, ""
    state = self.route.update()
    best, decel, source = None, 0.0, ""
    if s["curve"]:
      v = self.route.cached_map_curve_speed_kph(state, v_ego * 3.6, s["factor"], s["lower"], s["curve_decel"])
      if v is not None:
        best, decel, source = v, s["curve_decel"], "route"
    if turn:
      limits = [x for x in self.route.speed_limits_kph(state, s["turn_speed"], s["end_time"], NOO_TURN_DECEL) if x is not None]
      if limits and (best is None or min(limits) < best):
        best, decel, source = min(limits), NOO_TURN_DECEL, "noo"
    return best, decel, source
