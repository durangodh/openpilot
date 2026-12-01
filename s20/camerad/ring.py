"""Reader for the frame rings written by the Android camera bridge (s20/android/src/s20cam/RingWriter.java)."""
import mmap, os, struct, time

MAGIC, HEADER = 0x43303253, 4096


class Ring:
  def __init__(self, path: str):
    self.f = open(path, "rb")
    self.mm = mmap.mmap(self.f.fileno(), 0, access=mmap.ACCESS_READ)
    magic, ver, self.width, self.height, self.frame_size, self.slots = struct.unpack_from("<6I", self.mm, 0)
    assert magic == MAGIC and ver == 1, f"{path}: not an s20cam ring (magic {magic:#x} version {ver})"
    self.focal, flags = struct.unpack_from("<fI", self.mm, 32)
    self.flipped = bool(flags & 1)
    self.picked = bool(flags & 2)  # the bridge already wrote only the 20 Hz frames the model gets

  def latest_id(self) -> int:
    return struct.unpack_from("<Q", self.mm, 24)[0] - 1  # -1: nothing yet

  def sensor_ts(self, frame_id: int):
    """the sensor timestamp of frame_id (ns) without copying the frame, or None if it is not (or no longer) there"""
    meta = 64 + 32 * (frame_id % self.slots)
    seq, fid, sensor_ts, _ = struct.unpack_from("<4Q", self.mm, meta)
    return sensor_ts if seq == frame_id + 1 and fid == frame_id else None

  def read(self, frame_id: int):
    """(frame_id, sensor_ts_ns, written_ns, nv12 bytes) for frame_id, or None if it was overwritten or torn."""
    slot = frame_id % self.slots
    meta = 64 + 32 * slot
    seq, fid, sensor_ts, written = struct.unpack_from("<4Q", self.mm, meta)
    if seq != frame_id + 1 or fid != frame_id: return None
    off = HEADER + slot * self.frame_size
    data = self.mm[off:off + self.frame_size]
    if struct.unpack_from("<Q", self.mm, meta)[0] != seq: return None  # rewritten while copying
    return fid, sensor_ts, written, data

  def frame(self, frame_id: int):
    """like read, but the frame is a numpy view of the ring (no copy): copy it out, then check intact(frame_id)"""
    import numpy as np
    slot = frame_id % self.slots
    seq, fid, sensor_ts, written = struct.unpack_from("<4Q", self.mm, 64 + 32 * slot)
    if seq != frame_id + 1 or fid != frame_id: return None
    return fid, sensor_ts, written, np.frombuffer(self.mm, np.uint8, self.frame_size, HEADER + slot * self.frame_size)

  def intact(self, frame_id: int) -> bool:
    """frame_id is still complete in its slot (not being rewritten): what was copied from frame() is that frame"""
    return struct.unpack_from("<Q", self.mm, 64 + 32 * (frame_id % self.slots))[0] == frame_id + 1

  def wait_next(self, last_id: int, timeout: float = 1.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
      fid = self.latest_id()
      if fid > last_id and (r := self.read(fid)) is not None: return r
      time.sleep(0.002)
    return None


class RingWriter:
  """Writer for the same ring layout (s20camerad's HAL mode keeps road.ring for the screen app's camera view)."""
  def __init__(self, path: str, width: int, height: int, focal: float, slots: int = 4):
    self.w, self.h, self.slots = width, height, slots
    self.frame_size = width * height * 3 // 2
    size = HEADER + slots * self.frame_size
    # the same file, rewritten in place (not replaced): the screen app keeps its mapping of it across restarts
    fd = os.open(path, os.O_RDWR | os.O_CREAT, 0o644)
    os.ftruncate(fd, size)
    os.fchmod(fd, 0o644)
    self.f = os.fdopen(fd, "r+b")
    self.mm = mmap.mmap(self.f.fileno(), size)
    struct.pack_into("<6I", self.mm, 0, 0, 1, width, height, self.frame_size, slots)  # magic last
    for i in range(slots):
      struct.pack_into("<Q", self.mm, 64 + 32 * i, 0)
    struct.pack_into("<QfI", self.mm, 24, 0, focal, 2)  # nothing yet, focal, "picked" (every frame is one to show)
    struct.pack_into("<I", self.mm, 0, MAGIC)
    self.next_id = 0

  def write(self, y, uv, sensor_ts: int):
    """y: height x width, uv: height/2 x width (NV12), e.g. views of a strided buffer"""
    import numpy as np
    fid = self.next_id
    slot = fid % self.slots
    meta = 64 + 32 * slot
    struct.pack_into("<Q", self.mm, meta, 0)  # writing
    off = HEADER + slot * self.frame_size
    dst = np.frombuffer(self.mm, np.uint8, self.frame_size, off)
    dst[:self.w * self.h].reshape(self.h, self.w)[:] = y
    dst[self.w * self.h:].reshape(self.h // 2, self.w)[:] = uv
    struct.pack_into("<3Q", self.mm, meta + 8, fid, sensor_ts, boottime_ns())
    struct.pack_into("<Q", self.mm, meta, fid + 1)
    struct.pack_into("<Q", self.mm, 24, fid + 1)
    self.next_id += 1


def boottime_ns() -> int:
  return time.clock_gettime_ns(time.CLOCK_BOOTTIME)


def nv12_to_png(nv12: bytes, w: int, h: int, path: str):
  import numpy as np
  y = np.frombuffer(nv12, np.uint8, w * h).reshape(h, w).astype(np.float32)
  uv = np.frombuffer(nv12, np.uint8, w * h // 2, w * h).reshape(h // 2, w // 2, 2).astype(np.float32) - 128
  u = uv[..., 0].repeat(2, 0).repeat(2, 1); v = uv[..., 1].repeat(2, 0).repeat(2, 1)
  rgb = np.stack([y + 1.402 * v, y - 0.344 * u - 0.714 * v, y + 1.772 * u], -1).clip(0, 255).astype(np.uint8)
  import zlib
  raw = b"".join(b"\x00" + rgb[y].tobytes() for y in range(h))
  chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
  with open(path, "wb") as f:
    f.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) +
            chunk(b"IDAT", zlib.compress(raw, 3)) + chunk(b"IEND", b""))


if __name__ == "__main__":
  # python3 s20/camerad/ring.py /s20share/road.ring [seconds]: frame rate, latency, one snapshot (.png)
  import sys
  r = Ring(sys.argv[1])
  secs = float(sys.argv[2]) if len(sys.argv) > 2 else 5
  print(f"{sys.argv[1]}: {r.width}x{r.height}, focal {r.focal:.1f} px, {'rotated 180, ' if r.flipped else ''}{r.slots} slots")
  last, n, lat, gaps, t0 = r.latest_id(), 0, [], 0, time.monotonic()
  frame = None
  while time.monotonic() - t0 < secs:
    if (frame := r.wait_next(last)) is None: print("no frame for 1 s"); break
    gaps += frame[0] - last - 1 if last >= 0 else 0
    last = frame[0]; n += 1; lat.append((boottime_ns() - frame[2]) / 1e6)
  if n:
    print(f"{n / (time.monotonic() - t0):.1f} fps read, {gaps} frames skipped, bridge latency {sum(lat) / len(lat):.1f} ms avg, {max(lat):.1f} max")
    out = os.path.splitext(sys.argv[1])[0] + ".png"
    nv12_to_png(frame[3], r.width, r.height, out); print("snapshot:", out)
