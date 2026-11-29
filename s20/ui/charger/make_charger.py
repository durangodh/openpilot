#!/usr/bin/env python3
"""
The off-mode charging screen (Android's charger, LineageOS on the S20 FE) with g_blinker's boot logo: the charging ring
stays (it shows the battery level), the GENESIS logo goes in its middle where the percent digits were.

  python3 make_charger.py RING_PNG OUT_DIR [ANIMATION_TXT]

RING_PNG is the phone's /product/etc/res/images/charger/battery_scale.png: N frames of W x W in one PNG, interleaved
by rows (minui: PNG row y is row y // N of frame y % N, N in a "Frames" tEXt chunk). OUT_DIR gets
  battery_scale.png   the same layout with the logo in every frame
  animation.txt       the phone's, without percent_display (no digits over the logo)
  preview.png         one frame (about 60 %) on black as seen on the phone in the car (landscape), for a look
Frames are turned a quarter clockwise (the charger draws in portrait, the phone sits in landscape, camera left).
Only numpy (no Pillow on the phone): a small PNG reader / writer for 8-bit, non-interlaced PNGs.
"""
import os, struct, sys, zlib

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
LOGO = os.path.join(HERE, "genesis_logo.png")
CHANNELS = {0: 1, 2: 3, 4: 2, 6: 4}  # PNG colour type -> samples per pixel


def read_png(path):
  """-> (pixels H x W x 4 uint8 RGBA, {tEXt key: value}); Pillow when it is there (fast), else the reader below"""
  try:
    from PIL import Image
    im = Image.open(path)
    text = {k: v for k, v in getattr(im, "text", {}).items()}
    return np.array(im.convert("RGBA")), text
  except ImportError:
    pass
  return read_png_numpy(path)


def read_png_numpy(path):
  d = open(path, "rb").read()
  if d[:8] != b"\x89PNG\r\n\x1a\n":
    raise ValueError(f"{path}: not a PNG")
  i, idat, text, plte, trns = 8, [], {}, None, None
  w = h = depth = ctype = interlace = 0
  while i < len(d):
    n, = struct.unpack(">I", d[i:i + 4])
    kind, body = d[i + 4:i + 8], d[i + 8:i + 8 + n]
    if kind == b"IHDR":
      w, h, depth, ctype, _, _, interlace = struct.unpack(">IIBBBBB", body)
    elif kind == b"IDAT":
      idat.append(body)
    elif kind == b"PLTE":
      plte = np.frombuffer(body, np.uint8).reshape(-1, 3)
    elif kind == b"tRNS":
      trns = np.frombuffer(body, np.uint8)
    elif kind == b"tEXt":
      k, _, v = body.partition(b"\0")
      text[k.decode()] = v.decode()
    i += 12 + n
  if depth != 8 or interlace:
    raise ValueError(f"{path}: only 8-bit non-interlaced PNGs (depth {depth}, interlace {interlace})")
  ch = 1 if ctype == 3 else CHANNELS[ctype]
  raw = np.frombuffer(zlib.decompress(b"".join(idat)), np.uint8).reshape(h, 1 + w * ch)
  out = np.zeros((h, w * ch), np.uint8)
  prev = np.zeros(w * ch, np.uint8)
  for y in range(h):
    f, row = raw[y, 0], raw[y, 1:]
    if f == 0:
      cur = row.copy()
    elif f == 1:  # Sub: a running sum per channel
      cur = (np.cumsum(row.reshape(w, ch).astype(np.int64), axis=0) & 255).astype(np.uint8).reshape(-1)
    elif f == 2:  # Up
      cur = ((row.astype(np.int64) + prev) & 255).astype(np.uint8)
    elif f in (3, 4):  # Average / Paeth: sequential, on Python ints
      r, b, c = row.tolist(), prev.tolist(), [0] * len(row)
      for x in range(len(r)):
        a = c[x - ch] if x >= ch else 0
        if f == 3:
          p = (a + b[x]) >> 1
        else:
          cc = b[x - ch] if x >= ch else 0
          pa, pb, pc = abs(b[x] - cc), abs(a - cc), abs(a + b[x] - 2 * cc)
          p = a if pa <= pb and pa <= pc else (b[x] if pb <= pc else cc)
        c[x] = (r[x] + p) & 255
      cur = np.array(c, np.uint8)
    else:
      raise ValueError(f"filter {f}")
    out[y] = prev = cur
  px = out.astype(np.uint8).reshape(h, w, ch)
  if ctype == 3:
    rgba = np.concatenate([plte[px[..., 0]], np.full((h, w, 1), 255, np.uint8)], axis=2)
    if trns is not None:
      a = np.full(256, 255, np.uint8)
      a[:len(trns)] = trns
      rgba[..., 3] = a[px[..., 0]]
    return rgba, text
  if ch == 1:
    px = np.repeat(px, 3, axis=2)
  elif ch == 2:
    px = np.concatenate([np.repeat(px[..., :1], 3, axis=2), px[..., 1:]], axis=2)
  if px.shape[2] == 3:
    px = np.concatenate([px, np.full((h, w, 1), 255, np.uint8)], axis=2)
  return px, text


def write_png(path, rgba, text=None):
  h, w, _ = rgba.shape

  def chunk(kind, body):
    return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body) & 0xffffffff)
  raw = np.concatenate([np.zeros((h, 1), np.uint8), rgba.reshape(h, w * 4)], axis=1).tobytes()
  out = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
  for k, v in (text or {}).items():
    out += chunk(b"tEXt", k.encode() + b"\0" + v.encode())
  out += chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
  with open(path, "wb") as f:
    f.write(out)


def resize(img, w, h):
  """area-average downscale (RGBA, premultiplied so transparent edges stay clean)"""
  src = img.astype(np.float64)
  src[..., :3] *= src[..., 3:4] / 255.0
  sh, sw = src.shape[:2]
  ys = (np.arange(h + 1) * sh / h).astype(int)
  xs = (np.arange(w + 1) * sw / w).astype(int)
  cum = np.zeros((sh + 1, sw + 1, 4))
  cum[1:, 1:] = src.cumsum(0).cumsum(1)
  s = cum[ys[1:]][:, xs[1:]] - cum[ys[:-1]][:, xs[1:]] - cum[ys[1:]][:, xs[:-1]] + cum[ys[:-1]][:, xs[:-1]]
  area = np.outer(np.diff(ys), np.diff(xs))[..., None]
  out = s / area
  a = out[..., 3:4]
  out[..., :3] = np.where(a > 0, out[..., :3] * 255.0 / np.maximum(a, 1e-6), 0)
  return np.clip(out + 0.5, 0, 255).astype(np.uint8)


def over(dst, src, x, y):
  """src (RGBA) over dst (RGBA) at x, y"""
  h, w = src.shape[:2]
  d = dst[y:y + h, x:x + w].astype(np.float64)
  s = src.astype(np.float64)
  sa, da = s[..., 3:4] / 255.0, d[..., 3:4] / 255.0
  oa = sa + da * (1 - sa)
  rgb = (s[..., :3] * sa + d[..., :3] * da * (1 - sa)) / np.maximum(oa, 1e-6)
  dst[y:y + h, x:x + w] = np.clip(np.concatenate([rgb, oa * 255], axis=2) + 0.5, 0, 255).astype(np.uint8)


def inner_radius(frame):
  """the free middle of the ring: distance from the centre to the nearest visible ring pixel (full ring frame)"""
  h, w = frame.shape[:2]
  lum = frame[..., :3].max(axis=2).astype(int) * frame[..., 3].astype(int) // 255
  yy, xx = np.mgrid[0:h, 0:w]
  r = np.hypot(xx - (w - 1) / 2, yy - (h - 1) / 2)
  ring = lum > 60
  return float(r[ring].min()) if ring.any() else w * 0.4


def make(ring_png, out_dir, animation=None, rotate=True):
  os.makedirs(out_dir, exist_ok=True)
  px, text = read_png(ring_png)
  n = int(text.get("Frames", "1"))
  h, w = px.shape[0] // n, px.shape[1]
  frames = [px[f::n] for f in range(n)]  # minui: rows interleaved
  r = inner_radius(frames[-1])
  logo, _ = read_png(LOGO)
  ys, xs = np.nonzero(logo[..., 3] > 8)  # the drawn part (wings + GENESIS) without the empty margin
  logo = logo[ys.min():ys.max() + 1, xs.min():xs.max() + 1]
  lh, lw = logo.shape[:2]
  k = 0.9 * r / np.hypot(lw / 2, lh / 2)  # the logo's corners stay inside the ring with 10 % room
  logo = resize(logo, max(1, int(lw * k)), max(1, int(lh * k)))
  lh, lw = logo.shape[:2]
  for i, f in enumerate(frames):
    over(f, logo, (w - lw) // 2, (h - lh) // 2)
    # the charger draws in portrait; the phone sits in landscape with its top (camera) on the left: turn the whole
    # frame (ring and logo) a quarter clockwise so it stands upright there
    if rotate:
      frames[i] = np.ascontiguousarray(np.rot90(f, k=-1))
  out = np.empty_like(px)
  for f in range(n):
    out[f::n] = frames[f]
  write_png(os.path.join(out_dir, "battery_scale.png"), out, {"Frames": str(n)})
  pick = frames[min(n - 1, int(n * 0.6))]
  if rotate:
    pick = np.ascontiguousarray(np.rot90(pick, k=1))  # as seen on the landscape phone in the car
  prev = np.zeros((h, w, 4), np.uint8)
  prev[..., 3] = 255
  over(prev, pick, 0, 0)
  write_png(os.path.join(out_dir, "preview.png"), prev)
  if animation:
    lines = open(animation).read().splitlines()
    keep = [("# s20: no percent digits over the logo: " + ln) if ln.strip().startswith("percent_display:") else ln for ln in lines]
    with open(os.path.join(out_dir, "animation.txt"), "w") as fo:
      fo.write("\n".join(keep) + "\n")
  return {"frames": n, "size": w, "inner_radius": round(r, 1), "logo": (lw, lh)}


if __name__ == "__main__":
  print(make(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else None))
