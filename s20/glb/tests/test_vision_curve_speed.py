"""g_blinker selfdrive/controls/lib/tests/test_vision_curve_speed.py (verbatim; its cruise_helper wiring test is
replaced by the s20 wiring tests below), plus s20: VisionCurveCap settings and the planner hook."""
import os
import tempfile
from types import SimpleNamespace as NS

import numpy as np
import pytest

from s20.glb.vision_curve_speed import VisionCurveSpeed, curve_speed_target, UNLIMITED_SPEED
from s20.navi import params_extra
from s20.glb.params import Params
from s20.glb.vision_curve import VisionCurveCap


def model(curve_at=0, curvature=0.02, speed=20.0):
  t = np.linspace(0.0, 10.0, 33)
  yaw = np.zeros(33)
  yaw[curve_at:] = speed * curvature
  return NS(position=NS(x=t * speed, y=np.zeros(33), t=t),
            velocity=NS(x=np.full(33, speed)), orientationRate=NS(z=yaw))


def target(md, **kwargs):
  args = dict(factor=1.0, minimum_speed=5 / 3.6, approach_decel=1.2)
  args.update(kwargs)
  return curve_speed_target(md, **args)


def test_near_and_far_identical_curves_have_different_approach_caps():
  near, far = model(), model(curve_at=8)
  assert target(near) == pytest.approx(np.sqrt(1.9 / 0.02))
  # Braking starts a response distance earlier: 20 m/s * (1 + 1.2 / 1.6) s = 35 m.
  far_distance = 8 * (10.0 / 32) * 20.0
  assert target(far) == pytest.approx(np.sqrt(1.9 / 0.02 + 2 * 1.2 * (far_distance - 35.0)))
  assert target(far) > target(near)


def test_response_distance_grows_with_speed_and_acceleration():
  far = model(curve_at=8)
  assert target(far, v_ego=20.0, a_ego=1.0) < target(far, v_ego=20.0, a_ego=0.0)
  assert target(far, v_ego=0.0) > target(far, v_ego=20.0)


def test_single_yaw_spike_is_ignored_by_three_node_median():
  md = model(curvature=0.0)
  md.orientationRate.z[6] = 20.0 * 0.05
  assert target(md) == UNLIMITED_SPEED
  md.orientationRate.z[6:9] = 20.0 * 0.05
  assert target(md) < UNLIMITED_SPEED


def test_only_first_six_seconds_and_180_metres_are_used():
  late = model(curve_at=20)            # t = 6.25 s
  assert target(late) == UNLIMITED_SPEED
  fast = model(curve_at=19, speed=40.0)  # t = 5.9 s but 236 m ahead
  assert target(fast) == UNLIMITED_SPEED


def test_slow_model_nodes_are_not_used_for_curvature():
  md = model()
  md.velocity.x[:] = 2.5
  md.orientationRate.z[:] = 2.5 * 0.02
  assert target(md) == UNLIMITED_SPEED


def test_turning_geometry_is_independent_of_model_speed():
  assert target(model(speed=5)) == pytest.approx(target(model(speed=25)))


def test_each_sample_uses_its_own_predicted_speed():
  md = model()
  md.velocity.x = np.linspace(20, 5, 33)
  md.orientationRate.z = md.velocity.x * 0.02
  assert target(md) == pytest.approx(np.sqrt(1.9 / 0.02))


def test_factor_minimum_and_approach_settings_remain_effective():
  assert target(model(), factor=2) < target(model(), factor=1)
  assert target(model(), minimum_speed=15) == 15
  assert target(model(curve_at=12), approach_decel=0.3) < target(model(curve_at=12), approach_decel=1.2)


@pytest.mark.parametrize('field', ['x', 'y', 't', 'speed', 'yaw'])
@pytest.mark.parametrize('bad', ['short', 'nan', 'inf'])
def test_invalid_arrays_are_rejected(field, bad):
  md = model()
  owner, name = (md.velocity, 'x') if field == 'speed' else ((md.orientationRate, 'z') if field == 'yaw' else (md.position, field))
  value = getattr(owner, name).copy()
  if bad == 'short':
    value = value[:-1]
  else:
    value[5] = float(bad)
  setattr(owner, name, value)
  assert target(md) is None


def test_reversed_time_and_negative_speed_are_rejected():
  md = model()
  md.position.t[4] = md.position.t[3]
  assert target(md) is None
  md = model()
  md.velocity.x[3] = -1
  assert target(md) is None


def test_stopped_or_straight_model_does_not_request_curve_braking():
  assert target(model(speed=0)) == UNLIMITED_SPEED
  assert target(model(curvature=0)) == UNLIMITED_SPEED


def test_restrict_immediately_release_after_confirmed_fresh_frames():
  control = VisionCurveSpeed()
  def update(md, new_frame=True):
    return control.update(md, 1, 5 / 3.6, 1.2, 0.05, new_frame=new_frame)
  first = update(model())
  assert first == pytest.approx(target(model()))
  straight = model(curvature=0)
  # Not yet confirmed: fewer than 3 frames / 0.2 s of fresh geometry.
  assert update(straight) == first
  assert update(straight) == first
  assert update(straight) == first
  # Re-reading the same frame never confirms a release.
  assert update(straight, new_frame=False) == first
  # The curve frame is still inside the 0.25 s window, so the cap holds...
  assert update(straight) == first
  # ...and releases as soon as only fresh straight frames remain.
  assert update(straight) == UNLIMITED_SPEED
  assert update(model(curvature=0.04)) == pytest.approx(target(model(curvature=0.04)))


def test_dropouts_hold_then_ramp_and_valid_detection_can_restrict_again():
  control = VisionCurveSpeed()
  first = control.update(model(), 1, 5 / 3.6, 1.2, 0.2)
  assert control.update(None, 1, 5 / 3.6, 1.2, 0.2) == first
  assert control.update(None, 1, 5 / 3.6, 1.2, 0.2) == pytest.approx(first + 0.2 * 2.0)
  assert control.update(model(), 1, 5 / 3.6, 1.2, 0.2) == first
  control.reset()
  assert control.target == UNLIMITED_SPEED


# ---- s20: settings (g_blinker cruise_helper read_curve_params) and master's planner ----


@pytest.fixture
def params():
  with tempfile.TemporaryDirectory() as d:
    params_extra._dir = d
    try:
      yield Params()
    finally:
      params_extra._dir = None


def test_cap_off_by_default_and_resets(params):
  cap = VisionCurveCap(params)
  assert cap.cap(model(), True, 20.0, 0.0) == (None, 0.0)
  params.put("TurnVisionControl", "1")
  cap = VisionCurveCap(params)
  kph, decel = cap.cap(model(), True, 20.0, 0.0)
  # defaults as g_blinker: factor 120 %, lower limit 30 km/h, decel = camera decel 80 -> 0.8 m/s^2
  assert decel == pytest.approx(0.8)
  assert kph == pytest.approx(target(model(), factor=1.2, minimum_speed=30 / 3.6, approach_decel=0.8, v_ego=20.0) * 3.6)
  params.put("TurnVisionControl", "0")
  cap.next_read = 0.0
  assert cap.cap(model(), True, 20.0, 0.0)[0] is None
  assert cap.curve.target == UNLIMITED_SPEED


def test_cap_settings(params):
  params.put("TurnVisionControl", "1")
  base = VisionCurveCap(params).cap(model(), True, 20.0, 0.0)[0]
  params.put("AutoCurveSpeedFactor", "200")  # more curvature -> slower
  assert VisionCurveCap(params).cap(model(), True, 20.0, 0.0)[0] < base
  params.put("AutoCurveSpeedFactor", "120")
  params.put("AutoCurveSpeedLowerLimit", "60")
  assert VisionCurveCap(params).cap(model(curvature=0.2), True, 20.0, 0.0)[0] == pytest.approx(60)
  params.put("AutoCurveSpeedDecelRate", "150")
  assert VisionCurveCap(params).cap(model(), True, 20.0, 0.0)[1] == pytest.approx(1.5)


def test_straight_road_and_bad_model_give_no_cap(params):
  params.put("TurnVisionControl", "1")
  cap = VisionCurveCap(params)
  assert cap.cap(model(curvature=0), True, 20.0, 0.0)[0] is None
  assert cap.cap(model(), False, 20.0, 0.0)[0] is None  # invalid frame: not a curve


class SM(dict):
  def __init__(self, md, a_ego=0.0, ok=True):
    super().__init__(modelV2=md, carState=NS(aEgo=a_ego))
    self.valid = {"modelV2": ok}
    self.alive = {"modelV2": ok}


def test_planner_hook_caps_cruise_and_widens_decel(params, monkeypatch):
  monkeypatch.setenv("S20_NAVI_DIR", params_extra._dir)
  from s20.navi import planner_hook
  monkeypatch.setattr(planner_hook, "CTRL_FILE", os.path.join(params_extra._dir, "ctrl.json"))
  hook = planner_hook.NaviPlannerHook()
  hook.vision = VisionCurveCap(params)
  v, a_min = hook.apply(100 / 3.6, 20.0, True, -0.5, False, SM(model()))
  assert v == 100 / 3.6 and a_min == -0.5  # TurnVisionControl off
  params.put("TurnVisionControl", "1")
  hook.vision = VisionCurveCap(params)
  v, a_min = hook.apply(100 / 3.6, 20.0, True, -0.5, False, SM(model()))
  assert v * 3.6 < 100 and a_min == pytest.approx(-1.2)
  v, _ = hook.apply(100 / 3.6, 20.0, False, -0.5, False, SM(model()))
  assert v == 100 / 3.6  # car's own longitudinal: nothing to cap
  hook.vision = VisionCurveCap(params)
  v, _ = hook.apply(100 / 3.6, 20.0, True, -0.5, False, SM(model(curvature=0)))
  assert v == 100 / 3.6  # straight
