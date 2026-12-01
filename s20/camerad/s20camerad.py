#!/usr/bin/env python3
"""
camerad for the Galaxy S20 FE: frames from the Android camera bridge (s20cam, ring files in /s20share) go out as
VisionIPC road frames and narrowRoadCameraState / wideRoadCameraState messages, like the comma 3 camerad.

The bridge makes the frames look like comma 3 frames (1928x1208, 2648 px road focal length), so with
deviceType "pc" and sensor "unknown" openpilot uses its comma 3 camera config. The S20 FE camera runs at a fixed
30 fps (the HAL ignores a 50 ms frame duration), so frames are picked on a 50 ms grid: 2 of every 3, 20 Hz on average.
The bridge does that itself now (ring flag "picked", only those frames are copied); an older bridge's rings are picked here.

Both cameras at once (the default: main camera = road, ultra-wide = wide, two sensors that do not expose a common
shutter): the bridge writes the road frames at 20 Hz and the wide frame closest in time to each (pick=pair; pick=0:
every frame of both, the road frames are then picked here). Each road frame goes out together with the wide frame
closest to it in time (at 30 fps at most ~17 ms apart), under the road frame's timestamp: modeld expects the pair to
start together like comma's synchronised cameras.
"""
import os, sys, time
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from ring import Ring, boottime_ns  # noqa: E402

from msgq.visionipc import VisionIpcServer  # noqa: E402
from openpilot.cereal import messaging  # noqa: E402
from openpilot.cereal.visionipc import VisionStreamType  # noqa: E402
from openpilot.system.camerad.cameras.nv12_info import get_nv12_info  # noqa: E402

SHARE = os.getenv("S20_SHARE", "/s20share")
PERIOD_NS = 50_000_000
VIPC_BUFFERS = 18
CAMERAS = [  # (ring file, message, stream)
  ("road.ring", "narrowRoadCameraState", VisionStreamType.VISION_STREAM_NARROW_ROAD),
  ("wide.ring", "wideRoadCameraState", VisionStreamType.VISION_STREAM_WIDE_ROAD),
]


class Picker:
  """Choose frames on a 50 ms grid from a faster camera: a frame is sent once it is within half a frame of the next slot."""
  def __init__(self):
    self.due = None

  def take(self, ts: int, frame_ns: int) -> bool:
    if self.due is None or ts - self.due > 2 * PERIOD_NS:  # first frame, or we fell behind: restart the grid
      self.due = ts
    if ts >= self.due - frame_ns // 2:
      self.due += PERIOD_NS
      return True
    return False


class Cam:
  def __init__(self, path: str, msg: str, stream):
    self.ring, self.msg, self.stream = Ring(path), msg, stream
    w, h = self.ring.width, self.ring.height
    self.stride, self.y_height, self.uv_height, self.size = get_nv12_info(w, h)
    self.uv_offset = self.stride * self.y_height
    self.buf = np.zeros(self.size, np.uint8)
    self.y = self.buf[:self.stride * h].reshape(h, self.stride)
    self.uv = self.buf[self.uv_offset:self.uv_offset + self.stride * (h // 2)].reshape(h // 2, self.stride)
    self.last_id, self.frame_id, self.picker, self.frame_ns = self.ring.latest_id(), 0, Picker(), 33_333_333
    self.prev_ts = None

  def to_vipc(self, nv12):
    """the frame (bytes, or a numpy view of the ring: then this is its only copy) into the strided VisionIPC layout"""
    w, h = self.ring.width, self.ring.height
    src = nv12 if isinstance(nv12, np.ndarray) else np.frombuffer(nv12, np.uint8)
    self.y[:, :w] = src[:w * h].reshape(h, w)
    self.uv[:, :w] = src[w * h:w * h * 3 // 2].reshape(h // 2, w)
    return self.buf


def closest_frame(ring, ts: int, wait: float = 0.03):
  """The frame in ring closest in time to ts (sensor ns): the last few slots, compared by their timestamps only (a frame
  is 3.5 MB: only the chosen one is copied, as a view (Ring.frame): send copies it once); while the newest frame is still older than ts, waits for the next one (up
  to wait seconds), which may be closer. None if the ring has nothing readable."""
  end = time.monotonic() + wait
  while True:
    lid = ring.latest_id()
    best, best_ts = None, None
    for fid in range(max(0, lid - 3), lid + 1):
      t = ring.sensor_ts(fid)
      if t is not None and (best is None or abs(t - ts) < abs(best_ts - ts)):
        best, best_ts = fid, t
    newest = ring.sensor_ts(lid) if lid >= 0 else None
    if newest is None or newest >= ts or time.monotonic() > end:
      return ring.frame(best) if best is not None else None
    time.sleep(0.002)


class HalSource:
  """A camera straight from the HAL bridge (s20cam halauto): frames are dma-bufs mapped here, cut into the comma-like
  frame and turned from NV21 into NV12 in one pass while copied into the VisionIPC layout (the only copy of a frame)."""
  def __init__(self, cam: str, msg: str, stream):
    from halcam import HalCamClient
    self.client = HalCamClient(cam, timeout=30)
    self.msg, self.stream = msg, stream
    self.frame_id = 0
    self.pending = None  # a frame read ahead (wide, waiting for its road frame)
    f = self.client.recv()  # the geometry comes before the first frame
    g = self.client.geometry
    self.g = g
    self.width, self.height, self.focal = g.out_w, g.out_h, g.focal
    self.stride, self.y_height, self.uv_height, self.size = get_nv12_info(g.out_w, g.out_h)
    self.uv_offset = self.stride * self.y_height
    self.buf = np.zeros(self.size, np.uint8)
    self.y = self.buf[:self.stride * g.out_h].reshape(g.out_h, self.stride)
    self.uv = self.buf[self.uv_offset:self.uv_offset + self.stride * (g.out_h // 2)].reshape(g.out_h // 2, self.stride)
    self.y[:] = 16    # black around the picture (comma frames are filled; the S20 leaves a few pixels at the sides)
    self.uv[:] = 128
    self.pending = f

  def next(self):
    if self.pending is not None:
      f, self.pending = self.pending, None
      return f
    return self.client.recv()

  def fill(self, f) -> int:
    """copy frame f into self.buf (cut, placed, NV21 -> NV12), give the buffer back; returns when it was received"""
    g, c = self.g, self.client
    c.sync(f, True)
    src = np.frombuffer(f.data, np.uint8)
    sy = src[:f.stride * f.height].reshape(f.height, f.stride)
    suv = src[f.uv_offset:f.uv_offset + f.stride * (f.height // 2)].reshape(f.height // 2, f.stride)
    self.y[g.off_y:g.off_y + g.cut_h, g.off_x:g.off_x + g.cut_w] = sy[g.cut_y:g.cut_y + g.cut_h, g.cut_x:g.cut_x + g.cut_w]
    cuv = suv[g.cut_y // 2:(g.cut_y + g.cut_h) // 2, g.cut_x:g.cut_x + g.cut_w]
    duv = self.uv[g.off_y // 2:(g.off_y + g.cut_h) // 2, g.off_x:g.off_x + g.cut_w]
    if g.nv21:  # V,U pairs -> U,V: each pair as one 16-bit word, byte-swapped (4-5x faster than a reversed view)
      np.copyto(duv.view(np.uint16), cuv.view(np.uint16).byteswap())
    else:
      duv[:] = cuv
    c.sync(f, False)
    del src, sy, suv, cuv
    f.data.release()
    c.release(f)
    return boottime_ns()


def main_hal():
  """s20cam halauto (camera bridge mode "hal"): road + wide straight from the HAL, one pair every 50 ms"""
  road = HalSource("0", "narrowRoadCameraState", VisionStreamType.VISION_STREAM_NARROW_ROAD)
  wide = HalSource("2", "wideRoadCameraState", VisionStreamType.VISION_STREAM_WIDE_ROAD)
  print(f"s20camerad: HAL bridge: road {road.width}x{road.height} focal {road.focal:.1f} (cut {road.g.cut_w}x{road.g.cut_h}),"
        f" wide {wide.width}x{wide.height} focal {wide.focal:.1f}, NV21 {road.g.nv21}/{wide.g.nv21}")
  pm = messaging.PubMaster([road.msg, wide.msg])
  vipc = VisionIpcServer("camerad")
  for c in (road, wide):
    vipc.create_buffers_with_sizes(c.stream, VIPC_BUFFERS, c.width, c.height, c.size, c.stride, c.uv_offset)
  vipc.start_listener()
  from ring import RingWriter
  preview = RingWriter(os.path.join(SHARE, "road.ring"), road.width, road.height, road.focal)  # the screen app's view

  def send(c, fid, sof, received_ns):
    vipc.send(c.stream, c.buf, c.frame_id, sof, sof + 1_000_000)
    dat = messaging.new_message(c.msg, valid=True)
    fd = getattr(dat, c.msg)
    fd.frameId = c.frame_id
    fd.frameIdSensor = fid
    fd.timestampSof = sof
    fd.timestampEof = sof + 1_000_000
    fd.processingTime = (boottime_ns() - received_ns) / 1e9
    fd.transform = [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0]
    pm.send(c.msg, dat)
    c.frame_id += 1

  sent, t_log, pair_dt, pairs, unpaired, copy_ms = 0, time.monotonic(), 0, 0, 0, 0.0
  last_wide_fid = None
  while True:
    f = road.next()
    fid, ts = f.frame_number, f.sensor_ts
    t0 = time.monotonic()
    got = road.fill(f)
    preview.write(road.y[:, :road.width], road.uv[:, :road.width], ts)
    copy_ms += (time.monotonic() - t0) * 1000
    send(road, fid, ts, got)
    sent += 1
    # its wide frame: requested together, so normally the next one; older ones are skipped, a newer one waits for the
    # next road frame. The two sensors are not triggered together: a request now and then catches the wide sensor one
    # frame later than the road one (pair 50 ms apart instead of ~17)
    while True:
      w = wide.next()
      if w.sensor_ts < ts - 40_000_000:
        w.data.release()
        wide.client.release(w)
        continue
      if w.sensor_ts > ts + 40_000_000:
        wide.pending = w
        unpaired += 1
        # modeld wants a wide frame with every road frame (else it drops the road frame): the last wide picture again
        if last_wide_fid is not None:
          send(wide, last_wide_fid, ts, boottime_ns())
        break
      t0 = time.monotonic()
      wgot = wide.fill(w)
      copy_ms += (time.monotonic() - t0) * 1000
      send(wide, w.frame_number, ts, wgot)  # under the road frame's start of frame, like comma's synchronised pair
      last_wide_fid = w.frame_number
      pair_dt += abs(w.sensor_ts - ts)
      pairs += 1
      break
    if time.monotonic() - t_log > 10:
      line = (f"s20camerad: {sent / (time.monotonic() - t_log):.1f} frames/s sent (HAL bridge), road/wide"
              f" {pair_dt / max(pairs, 1) / 1e6:.1f} ms apart on average, {unpaired} unpaired (last wide picture again), copy {copy_ms / max(sent, 1):.1f} ms per pair")
      print(line)
      try:
        with open(os.path.join(SHARE, "s20camerad.txt"), "w") as fh:
          fh.write(time.strftime("%H:%M:%S ") + line + "\n")
      except OSError:
        pass
      sent, t_log, pair_dt, pairs, unpaired, copy_ms = 0, time.monotonic(), 0, 0, 0, 0.0


def hal_mode() -> bool:
  try:
    with open(os.path.join(SHARE, "cam_active.txt")) as f:
      return f.read().strip() == "hal"
  except OSError:
    return False


def main():
  if hal_mode():
    return main_hal()
  cams = []
  for name, msg, stream in CAMERAS:
    path = os.path.join(SHARE, name)
    road = name == "road.ring"
    # the road camera may be (re)starting together with openpilot (autostart restart / mode change): wait for it
    for _ in range(30 if road else 0):
      if os.path.exists(path):
        break
      time.sleep(1)
    if not os.path.exists(path):
      print(f"s20camerad: no {path}, {msg} not published")
      continue
    # a ring left over from an earlier run (e.g. the wide camera) would make modeld wait for frames that never come.
    # Wait for a frame written in the last second; the bridge may be restarting (the ring starts again from frame 1)
    c, fresh, end = None, None, time.monotonic() + (30.0 if road else 3.0)
    while time.monotonic() < end:
      try:
        c = c or Cam(path, msg, stream)
        fid = c.ring.latest_id()
        r = c.ring.read(fid) if fid >= 0 else None
        if r is not None and boottime_ns() - r[2] < 1_000_000_000:
          fresh = r
          break
      except Exception:
        c = None  # header being rewritten by a restarting bridge
      time.sleep(0.05)
    if c is None or fresh is None:
      print(f"s20camerad: {path} is not being written (stale or camera off), {msg} not published")
      continue
    c.last_id = fresh[0]
    cams.append(c)
  if not cams:
    raise SystemExit(f"s20camerad: no camera rings in {SHARE}; start s20cam on the Android side first")

  road = next((c for c in cams if c.msg == "narrowRoadCameraState"), None)
  wide = next((c for c in cams if c.msg == "wideRoadCameraState"), None)
  # two separate cameras (every wide frame in its ring; the road frames picked by the bridge or here): the wide
  # frames follow the road frames
  pair = road is not None and wide is not None and not wide.ring.picked
  if pair:
    print("s20camerad: two cameras: each road frame goes out with the wide frame closest to it in time")
  pm = messaging.PubMaster([c.msg for c in cams])
  vipc = VisionIpcServer("camerad")
  for c in cams:
    vipc.create_buffers_with_sizes(c.stream, VIPC_BUFFERS, c.ring.width, c.ring.height, c.size, c.stride, c.uv_offset)
    print(f"s20camerad: {c.msg} {c.ring.width}x{c.ring.height} focal {c.ring.focal:.1f} px, stride {c.stride}")
  vipc.start_listener()

  def send(c, nv12, fid, sensor_ts, written_ns, sof=None):
    # nv12 is a view of the ring (Ring.frame): copied once into the VisionIPC layout, then checked that the bridge did
    # not rewrite the slot meanwhile (only after ~4 frames, so practically never)
    buf = c.to_vipc(nv12)
    if not c.ring.intact(fid):
      return False
    sof = sensor_ts if sof is None else sof
    vipc.send(c.stream, buf, c.frame_id, sof, sof + 1_000_000)
    dat = messaging.new_message(c.msg, valid=True)
    fd = getattr(dat, c.msg)
    fd.frameId = c.frame_id
    fd.frameIdSensor = fid
    fd.timestampSof = sof
    fd.timestampEof = sof + 1_000_000
    fd.processingTime = (boottime_ns() - written_ns) / 1e9
    fd.transform = [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0]
    pm.send(c.msg, dat)
    c.frame_id += 1
    return True

  sent, t_log, pair_dt, pairs, unpaired = 0, time.monotonic(), 0, 0, 0
  while True:
    idle = True
    for c in cams:
      if pair and c is wide:
        continue  # sent with the road frames
      fid = c.ring.latest_id()
      if 0 <= fid < c.last_id - 8:  # the bridge restarted: its frame ids start again from 0
        print(f"s20camerad: {c.msg} camera bridge restarted")
        c.last_id = fid - 1
      if fid <= c.last_id:
        continue
      idle = False
      r = c.ring.frame(fid)
      c.last_id = fid
      if r is None:
        continue
      _, sensor_ts, written_ns, nv12 = r
      if c.prev_ts is not None and 0 < sensor_ts - c.prev_ts < 200_000_000:
        c.frame_ns = (c.frame_ns * 7 + (sensor_ts - c.prev_ts)) // 8
      c.prev_ts = sensor_ts
      if not c.ring.picked and not c.picker.take(sensor_ts, c.frame_ns):
        continue
      if not send(c, nv12, fid, sensor_ts, written_ns):
        continue
      sent += 1
      if pair and c is road:
        w = closest_frame(wide.ring, sensor_ts)
        # sent with the road frame's start of frame, like comma's cameras that are triggered together: modeld takes a
        # road frame only once it is >= 25 ms after the last wide one, so a wide frame up to 17 ms later than its road
        # frame made it skip every road frame 33 ms after the previous one (model 10 Hz, 50 % frame drop)
        if w is not None and abs(w[1] - sensor_ts) < 40_000_000 and send(wide, w[3], w[0], w[1], w[2], sof=sensor_ts):
          pair_dt += abs(w[1] - sensor_ts)
          pairs += 1
        else:
          unpaired += 1
    if time.monotonic() - t_log > 10:
      extra = f", road/wide {pair_dt / max(pairs, 1) / 1e6:.1f} ms apart on average, {unpaired} unpaired" if pair else ""
      line = f"s20camerad: {sent / (time.monotonic() - t_log):.1f} frames/s sent{extra}"
      print(line)
      try:  # also a small file for SSH (the manager's output is in tmux)
        with open(os.path.join(SHARE, "s20camerad.txt"), "w") as f:
          f.write(time.strftime("%H:%M:%S ") + line + "\n")
      except OSError:
        pass
      sent, t_log, pair_dt, pairs, unpaired = 0, time.monotonic(), 0, 0, 0
    if idle:
      time.sleep(0.002)


if __name__ == "__main__":
  main()
