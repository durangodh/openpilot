"""s20: NOO turn decel / route curve decel (noo_speed.py) and route steering (route_steer.py) with g_blinker's
NavigationRouteData on a route file as s20navid writes it (guidance + route polyline + vehicle position)."""
import json, math, os, tempfile, time, unittest
from types import SimpleNamespace as NS

from s20.navi import params_extra
from s20.glb.navigation_route import NavigationRouteData
from s20.glb.noo_speed import NooSpeed
from s20.glb.route_steer import NooRouteSteer
from s20.glb.params import Params

LAT0, LON0 = 37.2, 127.05
M_LAT = 1 / 111320.0
M_LON = 1 / (111320.0 * math.cos(math.radians(LAT0)))


def right_turn_route(turn_at_m=40.0, radius=15.0):
  """north for turn_at_m, a quarter circle to the right, then east"""
  pts = [(0.0, y) for y in range(0, int(turn_at_m), 2)]
  for i in range(0, 91, 5):
    a = math.radians(i)
    pts.append((radius - radius * math.cos(a), turn_at_m + radius * math.sin(a)))
  pts += [(radius + x, turn_at_m + radius) for x in range(2, 150, 2)]
  return [{"lat": LAT0 + n * M_LAT, "lon": LON0 + e * M_LON} for e, n in pts]


def write_route(path, distance=40.0, turn_type=13, v_kph=30.0):
  now = int(time.time() * 1000)
  root = {"source": "tmap", "updated_at_ms": now,
          "stream_updated_at_ms": {k: now for k in ("guidance_current", "route", "vehicle", "navigation_status")},
          "guidance_current": {"turn_type": turn_type, "distance_m": distance, "main_text": "우회전"},
          "route": {"remain_distance_m": 2000, "polyline": right_turn_route(distance)},
          "vehicle": {"lat": LAT0, "lon": LON0, "heading": 0.0, "speed_kph": v_kph},
          "navigation_status": {"guidance_active": True}}
  with open(path, "w") as f:
    json.dump(root, f)


class Base(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    params_extra._dir = os.path.join(self.tmp.name, "params")
    os.makedirs(params_extra._dir)
    self.route_file = os.path.join(self.tmp.name, "route.json")
    self.p = Params()

  def tearDown(self):
    params_extra._dir = None
    self.tmp.cleanup()

  def put(self, **kv):
    for k, v in kv.items():
      self.p.put(k, str(v))


class TestNooSpeed(Base):
  def speed(self):
    return NooSpeed(NavigationRouteData(self.route_file), self.p)

  def test_turn_decel_only_with_noo_and_mode(self):
    write_route(self.route_file, distance=40.0)
    v = 50 / 3.6
    self.assertEqual(self.speed().cap(v, False)[0], None)  # NOO off
    self.put(NavigationOnOpenpilot=1, NooMode=1)
    self.assertEqual(self.speed().cap(v, False)[0], None)  # mode 1: steering without decel
    self.put(NooMode=0, NooTurnSpeed=30)
    kph, decel, src = self.speed().cap(v, False)
    self.assertEqual(src, "noo")
    self.assertEqual(decel, 1.2)
    self.assertLess(kph, 50)
    self.assertGreaterEqual(kph, 30)
    self.assertEqual(self.speed().cap(v, True)[0], None)  # braking: g_blinker leaves it to the driver
    self.put(NooMode=3)
    self.assertEqual(self.speed().cap(v, False)[2], "noo")

  def test_far_turn_limits_less(self):
    self.put(NavigationOnOpenpilot=1, NooMode=0)
    write_route(self.route_file, distance=40.0)
    near = self.speed().cap(60 / 3.6, False)[0]
    write_route(self.route_file, distance=300.0)
    far = self.speed().cap(60 / 3.6, False)[0]
    self.assertTrue(far is None or far > near)

  def test_route_curve(self):
    self.put(NavigationOnOpenpilot=1, NooMode=2, TurnVisionControl=1)  # lanes only + route curve
    write_route(self.route_file, distance=40.0, turn_type=11)  # keep going, the road itself bends
    kph, decel, src = self.speed().cap(70 / 3.6, False)
    self.assertEqual(src, "route")
    self.assertLess(kph, 70)
    self.assertGreaterEqual(kph, 30)  # AutoCurveSpeedLowerLimit


class TestRouteSteer(Base):
  def steer(self):
    return NooRouteSteer(NavigationRouteData(self.route_file), self.p)

  def noo(self, turn=1, cancel=False, trusted=True):
    return NS(nooTurnDirection=turn, nooDriverCancel=cancel, poseTrusted=trusted)

  def run_steer(self, rs, n, v_kph=15.0, model_k=0.0, **kw):
    out = model_k
    for _ in range(n):
      out = rs.apply(model_k, v_kph / 3.6, True, kw.get("pressed", False), kw.get("noo", self.noo()), 0.3)
    return out

  def test_off_by_default_and_without_noo(self):
    write_route(self.route_file)
    self.assertEqual(self.run_steer(self.steer(), 100), 0.0)
    self.put(NooRouteSteer=2)  # NOO itself off
    self.assertEqual(self.run_steer(self.steer(), 100), 0.0)

  def test_blends_route_curvature_toward_the_turn(self):
    self.put(NavigationOnOpenpilot=1, NooRouteSteer=2)
    write_route(self.route_file, distance=20.0)
    rs = self.steer()
    self.run_steer(rs, 100)  # 20 m before the turn: the share comes in, the route is still straight here
    self.assertAlmostEqual(rs.blend, 0.6, places=2)
    write_route(self.route_file, distance=4.0)  # entering the turn
    rs = self.steer()
    k = self.run_steer(rs, 100)  # 1 s: the 0.5 s blend-in is done
    self.assertLess(k, 0.0)  # right turn: negative curvature (left +)
    self.assertAlmostEqual(rs.blend, 0.6, places=2)  # full share at <= 20 km/h
    self.assertLessEqual(abs(k), 0.6 * 0.06 + 1e-6)

  def test_display_only_and_cancels(self):
    self.put(NavigationOnOpenpilot=1, NooRouteSteer=1)
    write_route(self.route_file, distance=20.0)
    rs = self.steer()
    self.assertEqual(self.run_steer(rs, 100, model_k=0.001), 0.001)  # display only
    self.assertGreater(rs.blend, 0.5)
    self.put(NooRouteSteer=2)
    rs = self.steer()
    self.run_steer(rs, 100)
    self.assertEqual(self.run_steer(rs, 1, pressed=True), 0.0)  # wheel touch: at once
    self.assertEqual(rs.blend, 0.0)
    self.run_steer(rs, 100)
    self.assertEqual(self.run_steer(rs, 1, noo=self.noo(cancel=True)), 0.0)  # driver cancel
    self.assertEqual(self.run_steer(self.steer(), 100, v_kph=55), 0.0)  # above 50 km/h
    self.assertEqual(self.run_steer(self.steer(), 100, noo=self.noo(turn=-1)), 0.0)  # wrong direction
    self.assertEqual(self.run_steer(self.steer(), 100, noo=self.noo(trusted=False)), 0.0)  # no GPS trust


if __name__ == "__main__":
  unittest.main()
