"""Client for the direct camera HAL bridge (s20/android/src/s20cam/hal/HalCam.java): frames as dma-bufs on an abstract
unix socket, mapped here without a copy. One 64-byte message per frame (the buffer's fd attached the first time), and
8 bytes back when done with the buffer ("S20R", index). Little endian, layout in HalCam.java."""
import fcntl, mmap, socket, struct, time
from dataclasses import dataclass

MSG = struct.Struct("<4i6i2q2i")  # magic type idx has_fd w h stride scanlines format size frame ts uv_off reserved
MAGIC_FRAME, MAGIC_RELEASE = 0x46303253, 0x52303253
# linux/dma-buf.h: DMA_BUF_IOCTL_SYNC = _IOW('b', 0, struct dma_buf_sync { __u64 flags; })
DMA_BUF_IOCTL_SYNC = 0x40086200
DMA_BUF_SYNC_READ, DMA_BUF_SYNC_START, DMA_BUF_SYNC_END = 1, 0, 4


@dataclass
class Geometry:
  """where the capture goes in the comma-like frame (s20cam.Plan), and the chroma order (type 2, sent once first)"""
  out_w: int
  out_h: int
  cut_x: int
  cut_y: int
  cut_w: int
  cut_h: int
  off_x: int
  off_y: int
  focal: float
  nv21: bool
  cam: int


HELLO = struct.Struct("<4i6if2i")  # magic type out_w out_h cut_x cut_y cut_w cut_h off_x off_y focal nv21 cam


@dataclass
class Frame:
  idx: int
  width: int
  height: int
  stride: int
  scanlines: int
  format: int
  size: int
  frame_number: int
  sensor_ts: int
  uv_offset: int
  data: memoryview  # the whole buffer, mapped (valid until release)


class HalCamClient:
  def __init__(self, cam: str = "0", sock: str | None = None, timeout: float = 5.0):
    self.name = sock or f"s20cam-hal-{cam}"
    self.s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    self.s.settimeout(timeout)
    end = time.monotonic() + timeout
    while True:
      try:
        self.s.connect("\0" + self.name)
        break
      except OSError:
        if time.monotonic() > end:
          raise
        time.sleep(0.1)
    self.fds: dict[int, int] = {}
    self.maps: dict[int, mmap.mmap] = {}
    self.geometry: Geometry | None = None

  def _recv(self):
    data, fds = b"", []
    while len(data) < MSG.size:
      msg, anc, _, _ = self.s.recvmsg(MSG.size - len(data), socket.CMSG_SPACE(4 * 4))
      if not msg:
        raise ConnectionError("camera bridge closed the socket")
      data += msg
      for level, typ, cdata in anc:
        if level == socket.SOL_SOCKET and typ == socket.SCM_RIGHTS:
          fds += list(struct.unpack(f"<{len(cdata) // 4}i", cdata[:len(cdata) // 4 * 4]))
    return MSG.unpack(data), fds

  def recv(self) -> Frame:
    while True:
      (magic, typ, idx, has_fd, w, h, stride, scan, fmt, size, fn, ts, uv_off, _), fds = self._recv()
      if magic != MAGIC_FRAME:
        raise ValueError(f"bad message magic {magic:#x}")
      if typ == 1:
        break
      if typ == 2:  # the same 64 bytes read as the geometry message
        raw = MSG.pack(magic, typ, idx, has_fd, w, h, stride, scan, fmt, size, fn, ts, uv_off, _)
        v = HELLO.unpack(raw[:HELLO.size])
        self.geometry = Geometry(*v[2:11], bool(v[11]), v[12])
    if fds:
      old = self.fds.pop(idx, None)
      if idx in self.maps:
        self.maps.pop(idx).close()
      if old is not None:
        import os
        os.close(old)
      self.fds[idx] = fds[0]
      self.maps[idx] = mmap.mmap(fds[0], size, mmap.MAP_SHARED, mmap.PROT_READ)
    if idx not in self.maps:
      raise ValueError(f"frame in buffer {idx} without its fd")
    return Frame(idx, w, h, stride, scan, fmt, size, fn, ts, uv_off, memoryview(self.maps[idx]))

  def sync(self, f: Frame, start: bool):
    """CPU cache coherence around reading a buffer the camera wrote (dma-buf sync: start before, end after)"""
    flags = DMA_BUF_SYNC_READ | (DMA_BUF_SYNC_START if start else DMA_BUF_SYNC_END)
    try:
      fcntl.ioctl(self.fds[f.idx], DMA_BUF_IOCTL_SYNC, struct.pack("<Q", flags))
    except OSError:
      pass

  def release(self, f: Frame):
    self.s.sendall(struct.pack("<2i", MAGIC_RELEASE, f.idx))

  def close(self):
    for m in self.maps.values():
      m.close()
    self.s.close()
