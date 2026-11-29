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


# other picture / packing formats a bootloader may use: counted with their first offsets (PNGs are cut out too)
MAGICS = {"png": b"\x89PNG\r\n\x1a\n", "gzip": b"\x1f\x8b\x08", "lz4": b"\x04\x22\x4d\x18", "zlib": b"\x78\x9c",
          "bmp": b"BM", "riff/webp": b"RIFF"}


def png_cut(data: bytes):
  out, i = [], data.find(MAGICS["png"])
  while i >= 0:
    j = data.find(b"IEND", i)
    if j < 0:
      break
    w, h = struct.unpack(">II", data[i + 16:i + 24]) if data[i + 12:i + 16] == b"IHDR" else (0, 0)
    out.append((i, j + 8 - i, (w, h)))
    i = data.find(MAGICS["png"], j)
  return out


def bmp_ok(data: bytes, i: int):
  if i + 30 > len(data):
    return None
  size, = struct.unpack("<I", data[i + 2:i + 6])
  hdr, = struct.unpack("<I", data[i + 14:i + 18])
  w, h = struct.unpack("<ii", data[i + 18:i + 26])
  if hdr in (40, 108, 124) and 0 < w <= 4000 and 0 < abs(h) <= 4000 and 54 <= size <= len(data) - i:
    return size, (w, abs(h))
  return None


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
  for off, n, (w, h) in png_cut(data):
    with open(os.path.join(outdir, f"at_{off:08x}.png"), "wb") as f:
      f.write(data[off:off + n])
    lines.append(f"at_{off:08x}.png  {n} bytes  {w}x{h}")
  i = data.find(b"BM")
  while i >= 0:
    b = bmp_ok(data, i)
    if b:
      n, (w, h) = b
      with open(os.path.join(outdir, f"at_{i:08x}.bmp"), "wb") as f:
        f.write(data[i:i + n])
      lines.append(f"at_{i:08x}.bmp  {n} bytes  {w}x{h}")
      i = data.find(b"BM", i + n)
    else:
      i = data.find(b"BM", i + 2)
  lines.append("other formats (count, first offsets):")
  for name, m in MAGICS.items():
    if name == "bmp":
      continue
    offs = [x.start() for x in re.finditer(re.escape(m), data)]
    lines.append(f"  {name}: {len(offs)}  " + " ".join(f"0x{o:x}" for o in offs[:8]))
  used = sum(1 for b in data if b) if len(data) < 64 << 20 else -1
  lines.append(f"non-zero bytes: {used} of {len(data)}")
  with open(os.path.join(outdir, "index.txt"), "w") as f:
    f.write("\n".join(lines) + "\n")
  print("\n".join(lines))


if __name__ == "__main__":
  main()
