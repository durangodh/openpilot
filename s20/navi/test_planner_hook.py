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

  def test_not_without_openpilot_long(self):
    params_extra.put_int("S20NaviSpeedCtrl", 1)
    v, a_min = self.hook().apply(100 / 3.6, 90 / 3.6, False, -0.5)
    self.assertAlmostEqual(v, 100 / 3.6)


if __name__ == "__main__":
  unittest.main()
