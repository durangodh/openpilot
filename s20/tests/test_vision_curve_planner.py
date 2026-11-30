"""
Integration: master's real LongitudinalPlanner (S20 hook) on a gentle curve at 100 km/h that master's own curve offset
(2.8 m/s^2 lateral) does not react to: with TurnVisionControl off the plan holds speed, with it on g_blinker's camera
curve decel (1.9 m/s^2 comfort) lowers the cruise target and the planner decelerates. Needs the native build.
"""
import os, tempfile, unittest

try:
  import openpilot.cereal.messaging as messaging
  HAVE_NATIVE = True
except Exception:  # noqa: BLE001
  HAVE_NATIVE = False


class SM(dict):
  def __init__(self, **msgs):
    super().__init__(**msgs)
    self.valid = dict.fromkeys(msgs, True)
    self.alive = dict.fromkeys(msgs, True)
    self.logMonoTime = dict.fromkeys(msgs, 0)


def messages(kph=100.0, curvature=0.003):
  import numpy as np
  from opendbc.car.structs import car
  from openpilot.selfdrive.controls.lib.longcontrol import LongCtrlState
  v = kph / 3.6
  t = np.linspace(0.0, 10.0, 33)
  md = messaging.new_message("modelV2")
  m = md.modelV2
  m.position.t, m.position.x, m.position.y, m.position.z = t.tolist(), (t * v).tolist(), [0.0] * 33, [0.0] * 33
  m.velocity.x, m.velocity.y, m.velocity.z = [v] * 33, [0.0] * 33, [0.0] * 33
  m.orientationRate.x, m.orientationRate.y, m.orientationRate.z = [0.0] * 33, [0.0] * 33, [v * curvature] * 33
  m.init("leadsV3", 3)  # modeld always sends three (no lead: probability 0); master's long MPC reads them
  cs = car.CarState.new_message()
  cs.vEgo, cs.vCruise = v, kph
  ctl = messaging.new_message("controlsState")
  ctl.controlsState.longControlState = LongCtrlState.pid
  sd = messaging.new_message("selfdriveState")
  sd.selfdriveState.enabled = True
  return SM(modelV2=md.modelV2, carState=cs.as_reader(), controlsState=ctl.controlsState, selfdriveState=sd.selfdriveState,
            radarState=messaging.new_message("radarState").radarState,
            vehicleParameters=messaging.new_message("vehicleParameters").vehicleParameters)


@unittest.skipUnless(HAVE_NATIVE, "needs msgq / acados built")
class TestVisionCurvePlanner(unittest.TestCase):
  def setUp(self):
    from s20.navi import params_extra
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = self.tmp.name
    self.saved = os.environ.get("S20_NAVI_DIR")
    os.environ["S20_NAVI_DIR"] = self.tmp.name

  def tearDown(self):
    from s20.navi import params_extra
    params_extra._dir = None
    if self.saved is None:
      os.environ.pop("S20_NAVI_DIR", None)
    else:
      os.environ["S20_NAVI_DIR"] = self.saved
    self.tmp.cleanup()

  def plan(self, turn_vision):
    from s20.navi import params_extra
    from opendbc.car.structs import car
    from openpilot.selfdrive.controls.lib import longitudinal_planner as lp
    params_extra.put_int("TurnVisionControl", turn_vision)
    saved, lp.S20 = lp.S20, True
    try:
      CP = car.CarParams.new_message()
      CP.openpilotLongitudinalControl = True
      planner = lp.LongitudinalPlanner(CP.as_reader(), init_v=100 / 3.6)
    finally:
      lp.S20 = saved
    planner.s20_navi.noo.next_read = planner.s20_navi.vision.next_read = 0.0
    sm = messages()
    for _ in range(40):  # 2 s of model frames
      planner.update(sm)
    return planner

  def test_gentle_curve(self):
    off = self.plan(0)
    self.assertAlmostEqual(off.curve_speed.accel_offset, 0.0)  # master's own curve offset: not this curve
    self.assertGreater(off.output_a_target, -0.1)
    on = self.plan(1)
    self.assertLess(on.output_a_target, -0.5)  # g_blinker's camera curve decel brakes for it
    from openpilot.selfdrive.controls.lib.longitudinal_mpc_lib.long_mpc import LongitudinalPlanSource
    self.assertEqual(on.mpc.source, LongitudinalPlanSource.cruise)


if __name__ == "__main__":
  unittest.main()
