"""closest_frame: pairing the wide camera's frames with the road frames when both cameras run at once."""
import os, sys, threading, time, unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))


class FakeRing:
  """latest_id / read like ring.Ring, 4 slots; frames (id, sensor_ts, written, data)"""
  def __init__(self):
    self.frames = []

  def add(self, ts):
    self.frames.append((len(self.frames), ts, ts, b"x"))

  def latest_id(self):
    return len(self.frames) - 1

  def sensor_ts(self, fid):
    if fid < 0 or fid >= len(self.frames) or fid < len(self.frames) - 4:
      return None
    return self.frames[fid][1]

  def read(self, fid):
    if fid < 0 or fid >= len(self.frames) or fid < len(self.frames) - 4:
      return None  # overwritten
    return self.frames[fid]


class TestClosestFrame(unittest.TestCase):
  def setUp(self):
    try:
      from s20camerad import closest_frame
    except ImportError as e:  # needs openpilot's messaging / visionipc
      raise unittest.SkipTest(f"s20camerad imports: {e}")
    self.closest = closest_frame

  def test_picks_the_nearest_of_the_last_frames(self):
    r = FakeRing()
    for ts in (0, 33_000_000, 66_000_000, 100_000_000):
      r.add(ts)
    self.assertEqual(self.closest(r, 70_000_000, wait=0)[1], 66_000_000)
    self.assertEqual(self.closest(r, 90_000_000, wait=0)[1], 100_000_000)

  def test_waits_for_a_newer_closer_frame(self):
    r = FakeRing()
    r.add(0)
    r.add(33_000_000)
    threading.Timer(0.01, lambda: r.add(66_000_000)).start()
    t0 = time.monotonic()
    self.assertEqual(self.closest(r, 60_000_000, wait=0.2)[1], 66_000_000)
    self.assertLess(time.monotonic() - t0, 0.15)  # stops as soon as a frame at or after ts came

  def test_gives_up_after_wait(self):
    r = FakeRing()
    r.add(0)
    t0 = time.monotonic()
    self.assertEqual(self.closest(r, 50_000_000, wait=0.03)[1], 0)
    self.assertLess(time.monotonic() - t0, 0.2)

  def test_copies_only_the_chosen_frame(self):
    r = FakeRing()
    for ts in (0, 33_000_000, 66_000_000, 100_000_000):
      r.add(ts)
    reads = []
    orig = r.read
    r.read = lambda fid: reads.append(fid) or orig(fid)
    self.closest(r, 70_000_000, wait=0)
    self.assertEqual(reads, [2])

  def test_empty_ring(self):
    self.assertIsNone(self.closest(FakeRing(), 1, wait=0))


if __name__ == "__main__":
  unittest.main()
