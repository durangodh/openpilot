#!/usr/bin/env python3
"""Direct camera HAL bridge test (s20halprobe runs it): frames from the HAL as dma-bufs, mapped here without a copy.
Prints the frame rate, the gaps between sensor timestamps, the buffer layout, and how long one CPU copy of a frame
takes (what s20camerad would do into VisionIPC), and saves one frame as two pictures: read as NV12 and as NV21 (the
one with right colours tells the layout).
  python3 s20/tests/halcam_test.py [cam=0] [seconds=15]"""
import os, sys, time
import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "camerad"))
from halcam import HalCamClient  # noqa: E402
from ring import nv12_to_png  # noqa: E402

cam = sys.argv[1] if len(sys.argv) > 1 else "0"
secs = float(sys.argv[2]) if len(sys.argv) > 2 else 15
out = "/s20share" if os.path.isdir("/s20share") else "."
c = HalCamClient(cam, timeout=10)
print(f"connected to @{c.name}")
n, t0, prev, gaps, copies, saved, last = 0, time.monotonic(), None, [], [], False, None
while time.monotonic() - t0 < secs:
  try:
    f = c.recv()
  except TimeoutError:
    print(f"no frame for 10 s after {n} frames (see the bridge log below)")
    break
  n += 1
  if prev is not None and f.sensor_ts > prev:
    gaps.append((f.sensor_ts - prev) / 1e6)
  prev = f.sensor_ts
  t = time.monotonic()
  c.sync(f, True)
  buf = np.frombuffer(f.data, np.uint8)
  y = buf[:f.stride * f.height].reshape(f.height, f.stride)[:, :f.width].copy()
  uv = buf[f.uv_offset:f.uv_offset + f.stride * (f.height // 2)].reshape(f.height // 2, f.stride)[:, :f.width].copy()
  c.sync(f, False)
  copies.append((time.monotonic() - t) * 1000)
  if not saved and n > 30:  # after the auto exposure settled
    for name, chroma in (("nv12", uv), ("nv21", uv.reshape(-1, 2)[:, ::-1].reshape(uv.shape))):
      nv12_to_png(np.concatenate([y.ravel(), chroma.ravel()]).tobytes(), f.width, f.height, f"{out}/halcam{cam}_{name}.png")
    saved = True
  last = f
  del buf
  c.release(f)
dt = time.monotonic() - t0
print(f"{n / dt:.1f} frames/s, sensor gap {np.mean(gaps) if gaps else 0:.1f} ms avg ({min(gaps) if gaps else 0:.1f}-{max(gaps) if gaps else 0:.1f}),"
      f" copy {np.mean(copies) if copies else 0:.1f} ms avg")
if last:
  print(f"layout: {last.width}x{last.height} stride {last.stride} scanlines {last.scanlines} uv offset {last.uv_offset}"
        f" size {last.size} format {last.format:#x}")
if saved:
  print(f"pictures: {out}/halcam{cam}_nv12.png and _nv21.png (the one with right colours is the layout)")
