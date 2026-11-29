import json, os, tempfile, time, unittest

from s20.navi import params_extra, planner_hook, speed


class TestPlannerHook(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = self.tmp.name
    self.guide = os.path.join(self.tmp.name, "guide.json")
    planner_hook.CTRL_FILE = os.path.join(self.tmp.name, "ctrl.json")
    speed.GUIDE_FILE = self.guide
    with open(self.guide, "w") as f:
      json.dump({"speed": {"sdi": {"type": 1, "distance_m": 300, "speed_limit_kph": 50}},
                 "stream_updated_at_ms": {"speed": time.time() * 1000}}, f)

  def tearDown(self):
    self.tmp.cleanup()

  def hook(self):
    h = planner_hook.NaviPlannerHook()
    h.guide = speed.GuideReader(self.guide)
    return h

  def test_off_by_default(self):
    v, a_min = self.hook().apply(100 / 3.6, 90 / 3.6, True, -0.5)
    self.assertAlmostEqual(v, 100 / 3.6)
    self.assertEqual(a_min, -0.5)
    info = json.load(open(planner_hook.CTRL_FILE))
    self.assertEqual(info["source"], "cam")  # still shown on the screen
    self.assertFalse(info["active"])

  def test_on_caps_and_widens_decel(self):
    params_extra.put_int("S20NaviSpeedCtrl", 1)
    v, a_min = self.hook().apply(100 / 3.6, 90 / 3.6, True, -0.5)
    cap = speed.calculate_navi_speed(300, 52.5, 7, 0.8)
    self.assertAlmostEqual(v, cap / 3.6, places=3)
    self.assertAlmostEqual(a_min, -1.2)

  def test_noo_turn_decel(self):
    from s20.glb.tests.test_noo_speed_steer import write_route
    from s20.glb.navigation_route import NavigationRouteData
    route = os.path.join(self.tmp.name, "route.json")
    write_route(route, distance=40.0)
    for k, v in (("NavigationOnOpenpilot", 1), ("NooMode", 0)):
      params_extra.put_int(k, v)
    h = self.hook()
    h.noo.route = NavigationRouteData(route)
    v, a_min = h.apply(80 / 3.6, 50 / 3.6, True, -0.5)
    self.assertLess(v, 50 / 3.6)  # slows for the turn 40 m ahead
    self.assertAlmostEqual(a_min, -1.4)  # g_blinker NOO_TURN_DECEL 1.2 + 0.2
    info = json.load(open(planner_hook.CTRL_FILE))
    self.assertEqual(info["noo_source"], "noo")
    v, _ = h.apply(80 / 3.6, 50 / 3.6, False, -0.5)  # stock longitudinal: nothing
    self.assertAlmostEqual(v, 80 / 3.6)
    h.noo.next_read = 0.0
    v, _ = h.apply(80 / 3.6, 50 / 3.6, True, -0.5, brake_pressed=True)
    self.assertAlmostEqual(v, 80 / 3.6)  # braking: the driver decides

  def test_not_without_openpilot_long(self):
    params_extra.put_int("S20NaviSpeedCtrl", 1)
    v, a_min = self.hook().apply(100 / 3.6, 90 / 3.6, False, -0.5)
    self.assertAlmostEqual(v, 100 / 3.6)


if __name__ == "__main__":
  unittest.main()
