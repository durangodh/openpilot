import time, unittest

from s20.navi.params_extra import DEFAULTS
from s20.navi.speed import NaviSpeed, speed_events, calculate_navi_speed, BUMP_PASS_HOLD_DIST, REAR_CAMERA_HOLD_DIST


def root(speed, age=0.0):
  return {"speed": speed, "stream_updated_at_ms": {"speed": (time.time() - age) * 1000}}


def drive(ns, make_speed, v_kph, start_m, steps, dt=0.05):
  """Drive toward a point at v_kph; the app reports the true distance; returns [(dist, cap)]."""
  out, d, t = [], start_m, 100.0
  for _ in range(steps):
    ev = speed_events(root(make_speed(d)), time.time()) if d > 0 else speed_events(root({}), time.time())
    cap, _, _ = ns.cap(ev, v_kph / 3.6, t)
    out.append((d, cap))
    d -= v_kph / 3.6 * dt
    t += dt
  return out


class TestNaviSpeed(unittest.TestCase):
  def test_formula(self):
    self.assertEqual(calculate_navi_speed(100, 63, 7, 0.8), 63)  # inside the safe distance: the target itself
    v = calculate_navi_speed(500, 63, 7, 0.8)
    self.assertAlmostEqual(v, (((63 / 3.6) ** 2 + 2 * 0.8 * (500 - 63 / 3.6 * 7)) ** 0.5) * 3.6, places=3)

  def test_camera_approach(self):
    ns = NaviSpeed(DEFAULTS)
    cam = lambda d: {"road_limit_kph": 60, "sdi": {"type": 1, "distance_m": d, "speed_limit_kph": 60}}
    trace = drive(ns, cam, 100, 600, 420)
    caps = [c for _, c in trace]
    self.assertTrue(all(c is not None for c in caps))
    self.assertGreater(caps[0], 100)  # far: no slowing yet
    self.assertTrue(all(b <= a + 1e-6 for a, b in zip(caps, caps[1:])))  # only goes down while approaching
    near = [c for d, c in trace if d < 60 / 3.6 * 1.05 * 7]
    self.assertTrue(near and all(abs(c - 63) < 0.01 for c in near))

  def test_bump_hold_after_passing(self):
    ns = NaviSpeed(DEFAULTS)
    bump = lambda d: {"sdi": {"type": 22, "distance_m": d}}
    trace = drive(ns, bump, 35, 40, 120)
    after = [c for d, c in trace if -BUMP_PASS_HOLD_DIST + 1 < d <= 0]
    self.assertTrue(after and all(c == 35 for c in after))  # held over the bump
    self.assertIsNone(trace[-1][1])  # released afterwards

  def test_section(self):
    ns = NaviSpeed(dict(DEFAULTS, AutoNaviSectionBoost=0))
    sec = {"section": {"active": True, "speed_limit_kph": 80, "remaining_distance_m": 3000}}
    cap, decel, info = ns.cap(speed_events(root(sec), time.time()), 20, 1.0)
    self.assertAlmostEqual(cap, 84.0)
    self.assertEqual(info["source"], "section")
    self.assertAlmostEqual(decel, 0.8)

  def test_section_boost_when_average_low(self):
    ns = NaviSpeed(DEFAULTS)
    t = 0.0
    for i in range(300):  # 15 s, app reports a 40 km/h average with 1.5 km left: needs ~87 km/h to reach 78 on average
      sec = {"section": {"active": True, "speed_limit_kph": 80, "remaining_distance_m": 1500 - i * 0.55, "average_speed_kph": 40}}
      cap, _, info = ns.cap(speed_events(root(sec), time.time()), 40 / 3.6, t)
      t += 0.05
    self.assertEqual(info["source"], "boost")
    self.assertGreater(cap, 84.0)
    self.assertLessEqual(cap, 94.0)  # 84 + AutoNaviSectionBoost (10)

  def test_stale_or_off_route_ignored(self):
    ns = NaviSpeed(DEFAULTS)
    cam = {"sdi": {"type": 1, "distance_m": 300, "speed_limit_kph": 50}}
    self.assertIsNone(ns.cap(speed_events(root(cam, age=10), time.time()), 20, 0)[0])
    off = dict(root(cam), navigation_status={"off_route": True})
    self.assertIsNone(ns.cap(speed_events(off, time.time()), 20, 0)[0])

  def test_rear_camera_held_after_passing(self):
    ns = NaviSpeed(DEFAULTS)
    rear = lambda d: {"sdi": {"type": 1, "distance_m": d, "speed_limit_kph": 50, "rear": True}}
    trace = drive(ns, rear, 50, 30, 120)
    after = [c for d, c in trace if -REAR_CAMERA_HOLD_DIST + 5 < d < -1]
    self.assertTrue(after and all(abs(c - 52.5) < 0.01 for c in after))

  def test_secondary_camera_used(self):
    sp = {"sdi": {"type": 99, "distance_m": 100}, "sdi_secondary": {"type": 1, "distance_m": 400, "speed_limit_kph": 70}}
    ev = speed_events(root(sp), time.time())
    self.assertEqual(ev["camera"]["limit"], 70)


if __name__ == "__main__":
  unittest.main()
