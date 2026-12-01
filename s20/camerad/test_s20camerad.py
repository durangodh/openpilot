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

  def frame(self, fid):  # Ring.frame: a view instead of a copy
    return self.read(fid)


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
    orig = r.frame
    r.frame = lambda fid: reads.append(fid) or orig(fid)
    self.closest(r, 70_000_000, wait=0)
    self.assertEqual(reads, [2])

  def test_empty_ring(self):
    self.assertIsNone(self.closest(FakeRing(), 1, wait=0))


class TestRingFrame(unittest.TestCase):
  """Ring.frame / intact on a real ring file (the layout RingWriter.java writes)"""
  def test_view_and_intact(self):
    import struct, tempfile
    import numpy as np
    from ring import Ring, HEADER, MAGIC
    w, h, slots = 64, 32, 4
    size = w * h * 3 // 2
    with tempfile.NamedTemporaryFile(suffix=".ring", delete=False) as f:
      buf = bytearray(HEADER + slots * size)
      struct.pack_into("<6I", buf, 0, MAGIC, 1, w, h, size, slots)
      struct.pack_into("<QfI", buf, 24, 6, 2648.0, 2)  # latest frame id 5
      for fid in (2, 3, 4, 5):
        struct.pack_into("<4Q", buf, 64 + 32 * (fid % slots), fid + 1, fid, 1000 + fid, 2000 + fid)
        buf[HEADER + (fid % slots) * size:HEADER + (fid % slots + 1) * size] = bytes([fid]) * size
      f.write(buf)
    try:
      r = Ring(f.name)
      fid, ts, written, view = r.frame(5)
      self.assertEqual((fid, ts, written), (5, 1005, 2005))
      self.assertIsInstance(view, np.ndarray)
      self.assertEqual(view.size, size)
      self.assertTrue((view == 5).all())
      self.assertTrue(r.intact(5))
      self.assertIsNone(r.frame(1))  # overwritten by frame 5 (same slot)
      self.assertFalse(r.intact(1))
      self.assertEqual(r.read(4)[3], bytes([4]) * size)
    finally:
      os.unlink(f.name)


class TestHalSource(unittest.TestCase):
  """HAL bridge mode: a dma-buf frame (NV21, padded rows) cut into the comma-like frame as NV12 in VisionIPC layout"""
  def test_fill_cuts_places_and_swaps_chroma(self):
    try:
      import numpy as np
      from s20camerad import HalSource
      from halcam import Geometry
      from openpilot.system.camerad.cameras.nv12_info import get_nv12_info
    except ImportError as e:
      raise unittest.SkipTest(f"s20camerad imports: {e}")
    W, H, stride, scan = 64, 48, 80, 52  # capture with padded rows / rows before the chroma
    src = np.zeros(stride * scan * 3 // 2 + stride * 4, np.uint8)
    y = src[:stride * H].reshape(H, stride)
    y[:, :W] = np.arange(H)[:, None]  # luma = row number
    uv = src[stride * scan:stride * scan + stride * (H // 2)].reshape(H // 2, stride)
    uv[:, 0:W:2], uv[:, 1:W:2] = 200, 50  # V=200, U=50
    released = []

    class FakeClient:
      geometry = None
      def sync(self, f, start): pass
      def release(self, f): released.append(f.idx)

    g = Geometry(out_w=68, out_h=40, cut_x=0, cut_y=4, cut_w=64, cut_h=40, off_x=2, off_y=0, focal=100.0, nv21=True, cam=0)
    hs = HalSource.__new__(HalSource)
    hs.client, hs.g = FakeClient(), g
    hs.width, hs.height = g.out_w, g.out_h
    hs.stride, hs.y_height, hs.uv_height, hs.size = get_nv12_info(g.out_w, g.out_h)
    hs.uv_offset = hs.stride * hs.y_height
    hs.buf = np.zeros(hs.size, np.uint8)
    hs.y = hs.buf[:hs.stride * g.out_h].reshape(g.out_h, hs.stride)
    hs.uv = hs.buf[hs.uv_offset:hs.uv_offset + hs.stride * (g.out_h // 2)].reshape(g.out_h // 2, hs.stride)
    hs.y[:], hs.uv[:] = 16, 128
    f = type("F", (), {})()
    f.idx, f.stride, f.height, f.uv_offset, f.data = 5, stride, H, stride * scan, memoryview(src.tobytes())
    hs.fill(f)
    self.assertEqual(released, [5])
    self.assertEqual(hs.y[0, 2], 4)             # first frame row = capture row 4 (cut_y)
    self.assertEqual(hs.y[39, 65], 43)
    self.assertEqual(hs.y[10, 0], 16)           # left of the picture stays black
    self.assertEqual(list(hs.uv[0, 2:6]), [50, 200, 50, 200])  # NV12: U first
    self.assertEqual(hs.uv[0, 0], 128)


if __name__ == "__main__":
  unittest.main()
