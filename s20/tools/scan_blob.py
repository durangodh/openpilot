#!/usr/bin/env python3
"""What is inside a partition backup (read only; mind that param holds the IMEI / serial number: do not share the output): known file signatures with their offsets, readable strings
(file names like logo.jpg show up here) and how much of it is empty.
  python3 s20/tools/scan_blob.py /s20share/bootlogo/param.orig.img [more strings: 1]"""
import re, sys, zlib, struct

SIGS = {
  b"\xff\xd8\xff": "JPEG", b"\x89PNG\r\n\x1a\n": "PNG", b"BM": None, b"\x1f\x8b\x08": "gzip",
  b"\x04\x22\x4d\x18": "lz4", b"\x28\xb5\x2f\xfd": "zstd", b"ustar": "tar header (at +257)", b"\x7fELF": "ELF",
  b"PK\x03\x04": "zip", b"GIF8": "GIF", b"RIFF": "RIFF/WEBP", b"\xfd7zXZ": "xz",
}

def bmp_ok(d, i):  # "BM" is common by chance: check the header sizes
  if i + 30 > len(d): return None
  size, _, off, hsz, w, h = struct.unpack_from("<IIIIii", d, i + 2)
  if hsz in (40, 108, 124) and 0 < w < 5000 and 0 < abs(h) < 5000 and size > 1000 and off < size:
    return f"BMP {w}x{abs(h)} {size} bytes"
  return None

def main():
  d = open(sys.argv[1], "rb").read()
  zero = d.count(0) + d.count(0xff)
  print(f"{sys.argv[1]}: {len(d)} bytes, {100 * zero / len(d):.0f} % 0x00/0xff (empty)")
  hits = []
  for sig, name in SIGS.items():
    for m in re.finditer(re.escape(sig), d):
      i = m.start()
      if sig == b"BM":
        n = bmp_ok(d, i)
        if n: hits.append((i, n))
      elif sig == b"ustar":
        hits.append((i - 257, name))
      else:
        hits.append((i, name))
  # zlib streams (78 01 / 78 9c / 78 da) that really inflate to something big
  for m in re.finditer(rb"\x78[\x01\x5e\x9c\xda]", d):
    try:
      out = zlib.decompressobj().decompress(d[m.start():m.start() + 4_000_000], 4_000_000)
      if len(out) > 10_000: hits.append((m.start(), f"zlib -> {len(out)} bytes"))
    except Exception:
      pass
  print(f"---- signatures ({len(hits)}):")
  for i, n in sorted(hits)[:80]:
    print(f"  0x{i:08x}  {n}")
  strs = [(m.start(), m.group().decode()) for m in re.finditer(rb"[ -~]{6,}", d)]
  print(f"---- readable strings ({len(strs)}), first {'all' if len(sys.argv) > 2 else 60}:")
  for i, s in strs[: None if len(sys.argv) > 2 else 60]:
    print(f"  0x{i:08x}  {s[:100]}")

if __name__ == "__main__":
  main()
