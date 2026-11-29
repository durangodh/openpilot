#!/usr/bin/env python3
"""
The pictures in a Samsung boot-screen partition, read from stdin: every JPEG (FFD8FF .. FFD9 with a frame header) goes
to <out>/at_<hex offset>.jpg and a line per picture to <out>/index.txt (offset, bytes, width x height, a file name
near it if the partition has one). Only pictures and *.jpg-style names leave: the Snapdragon "param" partition also
holds the IMEI and serial number (bootlogo.sh streams its root-only backup in here, nothing else is copied).
  python3 jpeg_cut.py OUTDIR < param.img
"""
import os, re, struct, sys


def jpeg_size(d: bytes):
  if d[:2] != b"\xff\xd8":
    return None
  i = 2
  while i + 9 < len(d):
    if d[i] != 0xFF:
      i += 1
      continue
    m = d[i + 1]
    if m in (0xC0, 0xC1, 0xC2):
      h, w = struct.unpack(">HH", d[i + 5:i + 9])
      return w, h
    if m in (0xD8, 0x01) or 0xD0 <= m <= 0xD7:
      i += 2
      continue
    i += 2 + struct.unpack(">H", d[i + 2:i + 4])[0]
  return None


def cut(data: bytes):
  """[(offset, bytes, (w, h))] of the JPEGs in data"""
  out, i = [], data.find(b"\xff\xd8\xff")
  while i >= 0:
    j = data.find(b"\xff\xd9", i + 3)
    size = None
    while j >= 0:
      size = jpeg_size(data[i:j + 2])
      if size is not None:
        break
      j = data.find(b"\xff\xd9", j + 2)
    if j < 0 or size is None:
      break
    out.append((i, j + 2 - i, size))
    i = data.find(b"\xff\xd8\xff", j + 2)
  return out


NAME = re.compile(rb"[A-Za-z0-9_\-]{1,40}\.(?:jpg|jpeg|bmp|png)")


def main():
  outdir = sys.argv[1]
  os.makedirs(outdir, exist_ok=True)
  data = sys.stdin.buffer.read()
  names = [(m.start(), m.group().decode()) for m in NAME.finditer(data)]
  lines = [f"partition: {len(data)} bytes, {len(names)} picture names"]
  lines += [f"  name at 0x{o:08x}: {n}" for o, n in names]
  for off, n, (w, h) in cut(data):
    with open(os.path.join(outdir, f"at_{off:08x}.jpg"), "wb") as f:
      f.write(data[off:off + n])
    lines.append(f"at_{off:08x}.jpg  {n} bytes  {w}x{h}")
  with open(os.path.join(outdir, "index.txt"), "w") as f:
    f.write("\n".join(lines) + "\n")
  print("\n".join(lines))


if __name__ == "__main__":
  main()
