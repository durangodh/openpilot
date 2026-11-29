"""s20: g_blinker's camera (model path) curve decel in master's longitudinal planner.

g_blinker cruise_helper: with TurnVisionControl on, VisionCurveSpeed (vision_curve_speed.py, verbatim) turns every new
modelV2 frame into an approach speed (AutoCurveSpeedFactor, AutoCurveSpeedLowerLimit, AutoCurveSpeedDecelRate or the
camera decel AutoNaviSpeedDecelRate when 0) and the cruise speed is capped to it. Here s20/navi/planner_hook.py caps
master's cruise speed the same way; master's own curve offset (curve_speed.py) stays and the lower of the two wins.
Off: reset, no cap.
"""
import time

from s20.glb.vision_curve_speed import VisionCurveSpeed, UNLIMITED_SPEED

DT_MDL = 0.05  # plannerd runs on each new modelV2 frame (20 Hz)


def _clip(v, lo, hi):
  return max(lo, min(hi, v))


class VisionCurveCap:
  def __init__(self, params=None):
    self.params = params
    self.curve = VisionCurveSpeed()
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
        # g_blinker _param_or_default: 0 or unset -> the default
        try:
          v = int(float(p.get(k, encoding="utf8") or 0))
        except (TypeError, ValueError):
          v = 0
        return v if v > 0 else d
      curve_decel = num("AutoCurveSpeedDecelRate", 0)
      self.s = {
        "on": p.get_bool("TurnVisionControl"),
        "factor": _clip(num("AutoCurveSpeedFactor", 120), 50, 300) * 0.01,
        "lower": _clip(num("AutoCurveSpeedLowerLimit", 30), 5, 80),
        "decel": (_clip(curve_decel, 10, 300) if curve_decel > 0 else _clip(num("AutoNaviSpeedDecelRate", 80), 10, 300)) * 0.01,
      }
    except Exception:
      self.s = {}

  def cap(self, model, model_ok, v_ego, a_ego, dt=DT_MDL):
    """-> (limit km/h or None, approach decel m/s^2)"""
    self._read()
    s = self.s
    if not s or not s["on"]:
      self.curve.reset()
      return None, 0.0
    target = self.curve.update(model if model_ok else None, s["factor"], s["lower"] / 3.6, s["decel"], dt,
                               v_ego=v_ego, a_ego=a_ego)
    if target >= UNLIMITED_SPEED - 1e-3:
      return None, s["decel"]
    return target * 3.6, s["decel"]
