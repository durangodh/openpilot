import math, unittest

from openpilot.cereal import log
from s20.sensord.s20gpsd import fill, FIX_MAX_AGE_NS


def to_gps(g, now):
  return fill(log.Event.new_message().init("gpsLocationExternal"), g, now)

FIX = {"t": 10_000_000_000, "unix_ms": 1795920000000, "lat": 37.5665, "lon": 126.978, "alt": 38.5, "speed": 10.0,
       "bearing": 90.0, "acc": 3.5, "vacc": 5.0, "sacc": 0.4, "bacc": 2.0, "has_speed": True, "has_bearing": True,
       "sats": 14, "sats_seen": 30}


class TestS20Gpsd(unittest.TestCase):
  def test_fresh_fix(self):
    g = to_gps(FIX, FIX["t"] + 100_000_000)
    self.assertTrue(g.hasFix)
    self.assertAlmostEqual(g.latitude, 37.5665)
    self.assertAlmostEqual(g.speed, 10.0, places=4)
    self.assertEqual(g.satelliteCount, 14)
    self.assertEqual(str(g.source), "android")
    # bearing 90 deg = east: vNED = (0, 10, 0)
    self.assertAlmostEqual(g.vNED[0], 0.0, places=4)
    self.assertAlmostEqual(g.vNED[1], 10.0, places=4)
    self.assertEqual(g.unixTimestampMillis, FIX["unix_ms"])

  def test_old_fix_has_no_fix(self):
    self.assertFalse(to_gps(FIX, FIX["t"] + FIX_MAX_AGE_NS + 1).hasFix)

  def test_no_bearing(self):
    g = to_gps(dict(FIX, has_bearing=False), FIX["t"])
    self.assertEqual(list(g.vNED), [0.0, 0.0, 0.0])
    self.assertEqual(g.bearingAccuracyDeg, 180.0)
    self.assertTrue(math.isfinite(g.altitude))


if __name__ == "__main__":
  unittest.main()
