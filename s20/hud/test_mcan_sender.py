"""s20 glue: s20navid's guide file -> NavigationRouteData -> McanHud -> CanData on bus 1 (card)."""
import json, os, tempfile, time, unittest

from s20.hud import mcan_hud, navi_route


class TestMcanSender(unittest.TestCase):
  def test_guide_file_to_bus1_frames(self):
    with tempfile.TemporaryDirectory() as d:
      path = os.path.join(d, "guide.json")
      now = int(time.time() * 1000)
      guide = {  # as s20navid writes it (one key per stream)
        "source": "naver", "updated_at_ms": now,
        "stream_updated_at_ms": {"guidance_current": now, "speed": now, "route": now, "vehicle": now},
        "guidance_current": {"turn_type": 13, "distance_m": 290, "main_text": "서동탄역"},
        "speed": {"sdi": {"type": 1, "distance_m": 300, "speed_limit_kph": 40}},
        "route": {"remain_distance_m": 5000, "remain_time_sec": 600}, "vehicle": {"speed_kph": 50},
      }
      with open(path, "w") as f:
        json.dump(guide, f)
      sender = mcan_hud.McanHudSender()
      sender.route = navi_route.NavigationRouteData(path)
      sender.hud = mcan_hud.McanHud(options={"nav_app": 2})
      frames = []
      for _ in range(100):
        frames += sender.update(50 / 3.6)
      self.assertTrue(frames)
      self.assertTrue(all(f.src == mcan_hud.MCAN_BUS == 1 for f in frames))
      tbt = [f.dat.hex() for f in frames if f.address == mcan_hud.TBT_ADDR]
      self.assertEqual(set(tbt), {"0d08110c01220090"})  # right turn 290 m, the AVN's frame (g_blinker test)
      # fixed camera 40, and 50 km/h is over it (byte 1 bit 2)
      self.assertIn("04040000f0000fff", {f.dat.hex() for f in frames if f.address == mcan_hud.CAMERA_ADDR})
      self.assertTrue(any(f.address == mcan_hud.TEXT_ADDR for f in frames))

  def test_no_guidance_sends_nothing(self):
    sender = mcan_hud.McanHudSender()
    sender.route = navi_route.NavigationRouteData("/nonexistent/guide.json")
    self.assertEqual(sum((sender.update(10.) for _ in range(50)), []), [])


if __name__ == "__main__":
  unittest.main()
